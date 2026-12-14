(ns verdict.check
  "A Lexicon domain held to the system that carries it out. Every drawn step
   runs on the system, through an ADAPTER, and is executed by the model on the
   system's own projected world; the two are compared:

     :agreement      the system admits the step exactly when the model does
     :wrong-reason   both refused, and the system's reason is not the reason of
                     the first check that failed (the guard, the requirements
                     in declared order, the named outcome, the moves), where
                     every check before it is decided
     :ambiguous-guard  the action's `:where` bound more than once
     :world-diff     the predicted world is not the system's, attribute by
                     attribute, up to renaming of the ids the step created;
                     this is also the frame: what the model did not write must
                     not change
     :model          the model's own execution broke what it declares: a move
                     off an edge, a created entity not in an initial state
     :invariant      a declared invariant, or one compiled from multiplicity,
                     finds a violation in the system's world that it did not
                     find before the step
     :system-violation / :system-disagrees  the system's own violations
                     (`:violations`) name one the model does not, or the
                     model's invariants find none where the system does
     :inconsistent   the system's state is no longer the fold of its events
                     (`:consistent?`)

   Each is reported at the step that brings it about, never again at the
   steps after it.

   The run always continues from the system's state, so one disagreement does
   not cascade into every later step.

   A SPEC is `{:domain d :adapter a}` and optionally `:time` and `:compare`
   (`verdict.model/index`) and `:weights`. The adapter:

     {:init     (fn [] state)
      :step     (fn [state command] {:state :admitted? :refusal {:reason kw} :events})
      :project  (fn [state] world)            ; {kind {id {attribute value}}}
      :enact    (fn [action input state] command)   ; action as `describe-domain` gives it
      :consistent? (fn [state events] bool)   ; optional
      :violations  (fn [state] #{name})}      ; optional

   A TRACE is a vector of steps `{:action :input}`."
  (:require
   [verdict.generate :as gen]
   [verdict.model :as m]
   [verdict.query :as q]))

;; ── the spec ────────────────────────────────────────────────────────────────

(defn spec
  "A checked spec, indexed: throws for any problem `verdict.model/problems` or
   `weight-problems` finds, and for an adapter missing a function."
  [{:keys [domain adapter weights time compare] :as s}]
  (if (::ix s)
    s
    (let [ix (m/index domain {:time time :compare compare})
          ps (concat (m/problems ix) (m/weight-problems ix weights))]
      (when (seq ps)
        (throw (ex-info (str (count ps) " problem(s) in the declarations: " (pr-str (first ps))) {:problems (vec ps)})))
      (doseq [k [:init :step :project :enact]]
        (when-not (fn? (get adapter k))
          (throw (ex-info (str "the adapter has no " k) {:missing k}))))
      (assoc s ::ix ix))))

(defn index-of [s] (::ix (spec s)))

;; ── stats ───────────────────────────────────────────────────────────────────

(defn- deep-merge+ [a b]
  (cond (and (map? a) (map? b)) (merge-with deep-merge+ a b)
        (and (number? a) (number? b)) (+ a b)
        :else b))

(defn merge-stats [& ss] (reduce deep-merge+ {} ss))

(defn- frequencies-by [f xs]
  (reduce (fn [m x] (let [[k c] (f x)] (update m k #(merge-with + % c)))) {} xs))

;; ── one step ────────────────────────────────────────────────────────────────

(defn pinned
  "{kind #{id}}: the ids a step's input mints. An entity the step creates
   under one of them must have that id on the system too."
  [a input]
  (reduce (fn [m [k _ [tag kind]]]
            (if (and (= :mint tag) (some? (get input k))) (update m kind (fnil conj #{}) (get input k)) m))
          {} (:input a)))

(defn- system-check [ix adapter before state]
  (when-let [vf (:violations adapter)]
    (let [named (set (keep :system (:invariants ix)))
          sys (reduce disj (set (vf state)) (vf before))]
      (when (seq sys)
        (if (some named sys)
          {:kind :system-disagrees :system (vec (sort-by pr-str sys))}
          {:kind :system-violation :system (first (sort-by pr-str sys))})))))

(defn check-step
  "Run step `st` on the system from `state` (whose projection is `world`) and
   on the model. Returns {:state :world :events :admitted? :refusal :failures
   :stats :prediction :admission}."
  [ix adapter state world events {:keys [action input] :as st}]
  (let [a (m/action-of ix action)
        adm (m/admission ix world action input)
        cmd ((:enact adapter) a input state)
        {s2 :state :keys [admitted? refusal] new-events :events} ((:step adapter) state cmd)
        admitted? (boolean admitted?)
        reason (:reason refusal)
        pred (when (and admitted? (:admitted? adm)) (m/execute ix world action input))
        w2 (if admitted? ((:project adapter) s2) world)
        events' (if admitted? (into events new-events) events)
        diff (when pred (m/world-diff ix (:world pred) w2 {:before world :pinned (pinned a input)}))
        ;; only what the step broke: a violation the world held already was reported where it began
        viols (when admitted? (remove (set (m/violations ix world)) (m/violations ix w2)))
        failures
        (cond-> []
          (and admitted? (not (:admitted? adm)))
          (conj {:kind :agreement :action action :dir :system-admitted :model-reason (:reason adm)})
          (and (not admitted?) (:admitted? adm))
          (conj {:kind :agreement :action action :dir :system-refused :refusal refusal})
          (and (not admitted?) (not (:admitted? adm)) (:exact? adm) (not= reason (:reason adm)))
          (conj {:kind :wrong-reason :action action :system reason :model (:reason adm)})
          (:ambiguous? adm) (conj {:kind :ambiguous-guard :action action})
          (seq diff) (conj {:kind :world-diff :action action :diff (vec (take 6 diff)) :n (count diff)})
          (seq (:problems pred)) (conj {:kind :model :action action :problems (vec (take 4 (:problems pred)))})
          (seq viols) (conj {:kind :invariant :action action :invariant (:invariant (first viols)) :tuple (:tuple (first viols))})
          (and admitted? (empty? viols)) (as-> fs (if-let [f (system-check ix adapter state s2)] (conj fs (assoc f :action action)) fs))
          (and admitted? (:consistent? adapter) ((:consistent? adapter) state events)
               (not ((:consistent? adapter) s2 events')))
          (conj {:kind :inconsistent :action action}))
        world-ok? (and pred (empty? diff))
        reqs (filter :requirement (:checks adm))
        failed (filter #(false? (:passed? %)) (:checks adm))
        promised? (contains? (:promises ix) action)
        stats (merge-stats
               {:actions {action (cond-> {:drawn 1}
                                   admitted? (assoc :admitted 1)
                                   (not admitted?) (assoc :refused 1 :reasons {reason 1}))}}
               (if (and admitted? (:case pred)) {:cases {action {(:case pred) 1}}} {})
               {:requirements (into {} (for [{r :requirement p :passed?} reqs :when (not= :unknown p)]
                                         [r (cond-> {:checked 1}
                                              (false? p) (assoc :refused 1)
                                              (and (false? p) (= 1 (count failed))) (assoc :sole 1)
                                              (and (false? p) (not admitted?) (= reason (get-in ix [:requirements r :refusal])))
                                              (assoc :system-agreed 1)
                                              (and (false? p) admitted?) (assoc :system-admitted 1))]))}
               {:consequences (into {} (for [[cn {:keys [triggered bindings]}] (:fired pred)]
                                         [cn (cond-> {:triggered triggered :fired bindings}
                                               (pos? bindings) (assoc :steps-fired 1)
                                               (and (pos? bindings) world-ok?) (assoc :steps-fired-agreed 1))]))}
               {:promises (if (and admitted? promised?)
                            {action (if (:assumes? adm) {:admitted 1 :held 1} {:admitted 1 :broken 1})}
                            {})}
               {:edges (frequencies (for [rec (:trace pred), [a f t] (map (fn [[a _ f t]] [a f t]) (:edges rec))]
                                      [a f t (:by rec)]))}
               {:violations (frequencies (map :invariant viols))})]
    {:state (if admitted? s2 state) :world w2 :events events' :admitted? admitted? :refusal refusal
     :failures failures :stats stats :prediction pred :admission adm}))

;; ── obligations over a step ─────────────────────────────────────────────────

(defn obligation-stats
  "What one step did to the obligations, `held0` and `held1` being
   `verdict.model/obligations-held` before and after: per obligation :owed
   (it began to hold), :discharged (it stopped holding and the step was one
   of its alternatives), :dropped (it stopped holding any other way),
   :blocked (held after the step with no alternative the model admits), and,
   for a step drawn as owed, :drawn and :drawn-admitted."
  [held0 held1 st admitted?]
  (let [k0 (into {} (map (juxt :key identity)) held0)
        k1 (into {} (map (juxt :key identity)) held1)
        inc-in (fn [m o k] (update-in m [o k] (fnil inc 0)))]
    (as-> {} m
      (reduce (fn [m [k h]] (if (contains? k0 k) m (inc-in m (:obligation h) :owed))) m k1)
      (reduce (fn [m [k h]]
                (cond (contains? k1 k) m
                      (and admitted? (m/discharges? h st)) (inc-in m (:obligation h) :discharged)
                      :else (inc-in m (:obligation h) :dropped)))
              m k0)
      (reduce (fn [m [_ h]] (if (some :admitted? (:alternatives h)) m (inc-in m (:obligation h) :blocked))) m k1)
      (if-let [o (:obligation st)]
        (cond-> (inc-in m o :drawn) admitted? (inc-in o :drawn-admitted))
        m)
      (if (seq m) {:obligations m} {}))))

;; ── a case, a run ──────────────────────────────────────────────────────────

(def defaults (merge gen/defaults {:length 60 :cases 100 :seed 0}))

(defn signature
  "What names a failure across shrinking: its kind and what it is about, not
   where it happened."
  [f]
  (when f
    (cond-> (select-keys f [:kind :action :dir :invariant :system :model])
      (= :world-diff (:kind f)) (assoc :attrs (set (map (fn [[k _ a]] [k a]) (:diff f))))
      (= :model (:kind f)) (assoc :problems (set (map :problem (:problems f)))))))

(defn- held-in [ix w]
  (if (seq (:obligations ix))
    (let [e0 (gen/engine 0)]
      (vec (m/obligations-held ix w {:fill (fn [an in] (gen/fill-missing e0 ix w (m/action-of ix an) in))})))
    []))

(defn- reached
  "The keys step `st` reached (`verdict.generate/step-keys`)."
  [ix st res]
  (gen/step-keys ix st (:admission res) (:prediction res) (when (:admitted? res) (:world res))))

(defn run-case
  "One case of up to `:length` steps drawn from `engine`. Returns {:trace
   :failures [{:failure :trace}] :stats :state :world :seen}; `:state` and
   `:world` are where it ended, `:seen` the keys reached, from `:seen` given
   (`verdict.generate/explore`). Given `:observe {:init v :step f}`, `f` folds
   every step, its `check-step` result with its `:action` and `:input`, into
   the case's `:observed`."
  [s engine opts]
  (let [{:keys [adapter weights] :as s} (spec s)
        ix (::ix s)
        {:keys [length] :as opts} (-> (merge defaults opts) (update :weights #(merge weights %))
                                      (gen/case-profile engine))
        s0 ((:init adapter))
        w0 ((:project adapter) s0)]
    (loop [i 0 state s0 world w0 events [] trace [] failures [] stats {} held (held-in ix world)
           observed (get-in opts [:observe :init]) seen (into (set (:seen opts)) (gen/world-keys ix w0))]
      (let [st (when (< i length) (gen/draw-step engine ix world (assoc opts :seen seen)))]
        (if (nil? st)
          (cond-> {:trace trace :failures failures :state state :world world :seen seen
                   :stats (merge-stats stats {:obligations (frequencies-by (fn [h] [(:obligation h) {:outstanding 1}]) held)})}
            (:observe opts) (assoc :observed observed))
          (let [res (check-step ix adapter state world events st)
                trace (conj trace st)
                held' (if (:admitted? res) (held-in ix (:world res)) held)
                seen' (into seen (reached ix st res))]
            (recur (inc i) (:state res) (:world res) (:events res) trace
                   (into failures (map (fn [f] {:failure f :trace trace}) (:failures res)))
                   (merge-stats stats (:stats res) (obligation-stats held held' st (:admitted? res)))
                   held'
                   (if-let [f (get-in opts [:observe :step])]
                     (f observed (merge res (select-keys st [:action :input])))
                     observed)
                   seen')))))))

(defn replay
  "Trace `trace` from the system's start: `{:failure f :failures fs}` at the
   first step that fails a check (`fs` every check it fails, `f` the first),
   `{:invalid step}` when an admitted step breaks its actor's promise, else
   `{:state s :world w}`."
  [s trace]
  (let [{:keys [adapter] :as s} (spec s)
        ix (::ix s)
        s0 ((:init adapter))]
    (loop [state s0 world ((:project adapter) s0) events [] [st & more] trace]
      (if-not st
        {:state state :world world}
        (let [res (check-step ix adapter state world events st)]
          (cond
            (and (:admitted? res) (not (:assumes? (:admission res)))) {:invalid st}
            (seq (:failures res)) {:failure (first (:failures res)) :failures (:failures res)}
            :else (recur (:state res) (:world res) (:events res) more)))))))

(defn- fails-with?
  "Whether trace `trace`, replayed from the system's start, has a step that
   fails with signature `sig`. The replay goes on past a step that fails
   otherwise, from the system's state, as a run does; a step that breaks its
   actor's promise ends it, unanswered."
  [s trace sig]
  (let [{:keys [adapter] :as s} (spec s)
        ix (::ix s)
        s0 ((:init adapter))]
    (loop [state s0 world ((:project adapter) s0) events [] [st & more] trace]
      (when st
        (let [res (check-step ix adapter state world events st)]
          (cond
            (and (:admitted? res) (not (:assumes? (:admission res)))) false
            (some #(= sig (signature %)) (:failures res)) true
            :else (recur (:state res) (:world res) (:events res) more)))))))

(defn shrink
  "`trace` made as short as it can be, by deleting chunks of steps, while a
   step of it still fails with signature `sig`. A failure another step shows
   first does not stop the replay, so a trace that met two defects shrinks to
   the one asked about. A shorter trace in which an actor breaks a promise is
   no trace at all: shrinking never breaks one."
  [s trace sig]
  (let [ok? #(fails-with? s % sig)]
    (loop [trace (vec trace) size (max 1 (quot (count trace) 2))]
      (let [shorter (some (fn [i] (let [t (into (subvec trace 0 i) (subvec trace (min (count trace) (+ i size))))]
                                    (when (and (seq t) (ok? t)) t)))
                          (range 0 (count trace) size))]
        (cond shorter (recur shorter (min size (max 1 (quot (count shorter) 2))))
              (> size 1) (recur trace (quot size 2))
              :else (mapv #(select-keys % [:action :input]) trace))))))

(defn run
  "`:cases` cases from `:seed`, `:length` steps each. Each distinct failure (by
   `signature`) is shrunk once. Returns {:cases :steps :admitted
   :failure-count :failures [{:failure :trace :shrunk}] :stats :seen}, and with
   `:observe` each case's `:observed` in case order; a run with no failures
   passed."
  [s opts]
  (let [s (spec s)
        {:keys [cases seed] :as opts} (merge defaults opts)
        ;; the keys reached run on from case to case, so a case explores what the ones before it did not
        {:keys [results seen]} (reduce (fn [{:keys [seen] :as acc} i]
                                         (let [r (run-case s (gen/engine (+ seed i)) (assoc opts :seen seen))]
                                           (-> acc (update :results conj r) (assoc :seen (:seen r)))))
                                       {:results [] :seen (set (:seen opts))}
                                       (range cases))
        stats (apply merge-stats (map :stats results))
        firsts (vals (reduce (fn [m {:keys [failure] :as f}]
                               (let [k (signature failure)] (cond-> m (not (contains? m k)) (assoc k f))))
                             (sorted-map-by #(compare (pr-str %1) (pr-str %2)))
                             (mapcat :failures results)))
        acts (vals (:actions stats))]
    {:cases cases
     :seen seen
     :observed (when (:observe opts) (mapv :observed results))
     :steps (reduce + (map #(:drawn % 0) acts))
     :admitted (reduce + (map #(:admitted % 0) acts))
     :failure-count (count (mapcat :failures results))
     :failures (vec (for [{:keys [failure trace]} firsts]
                      {:failure failure :trace trace
                       :shrunk (if (:no-shrink opts) trace (shrink s trace (signature failure)))}))
     :stats stats}))

;; ── scenarios ───────────────────────────────────────────────────────────────

(defn run-scenario
  "Scenario `sc` (as `describe-domain` gives it) on the system and the model
   together: each step must be admitted, or refused for the reason it names,
   with every check passing, and each clause set of `:then` must find
   something in the final world. Returns {:name :ok? :steps [..] :then [..]
   :world}."
  [s {:keys [name steps then]}]
  (let [{:keys [adapter] :as s} (spec s)
        ix (::ix s)
        s0 ((:init adapter))]
    (loop [state s0 world ((:project adapter) s0) events [] [[an input r reason :as stp] & more] steps out []]
      (if-not stp
        (let [ex (vec (for [cls then] {:then cls :holds? (q/holds? (m/ctx ix world) cls {})}))]
          {:name name :steps out :then ex :world world
           :ok? (and (every? :ok? out) (every? :holds? ex))})
        (let [res (check-step ix adapter state world events {:action an :input input})
              want-admit? (not= :refused r)
              got (get-in res [:refusal :reason])]
          (recur (:state res) (:world res) (:events res) more
                 (conj out {:action an :input input :admitted? (:admitted? res)
                            :expected (if want-admit? :admitted [:refused reason]) :reason got
                            :failures (:failures res)
                            :ok? (and (= want-admit? (:admitted? res))
                                      (or want-admit? (= reason got))
                                      (empty? (:failures res)))})))))))

(defn scenarios
  "Every scenario of the spec's domain, run."
  [s]
  (let [s (spec s)]
    (mapv #(run-scenario s %) (get-in (::ix s) [:domain :scenarios]))))

;; ── what a run reached ─────────────────────────────────────────────────────

(defn coverage
  "What a run's `stats` reached and what it never did: actions never admitted
   or refused, named outcomes never taken, requirements never refused,
   consequences triggered but never fired (vacuous) or never triggered,
   lifecycle edges never taken, obligations never owed or never discharged,
   promises broken."
  [s {:keys [stats]}]
  (let [ix (index-of s)
        taken (set (map (fn [[a f t]] [a f t]) (keys (:edges stats))))]
    {:actions-never-admitted (vec (for [a (:action-order ix) :when (zero? (get-in stats [:actions a :admitted] 0))] a))
     :actions-never-refused (vec (for [a (:action-order ix) :when (zero? (get-in stats [:actions a :refused] 0))] a))
     :cases-never-taken (vec (for [a (:action-order ix), c (:cases (m/action-of ix a))
                                   :when (zero? (get-in stats [:cases a (:case c)] 0))]
                               [a (:case c)]))
     :requirements-never-refused (vec (for [[r rd] (sort-by (comp str key) (:requirements ix))
                                            :when (and (:holds rd) (zero? (get-in stats [:requirements r :refused] 0)))]
                                        r))
     :consequences-never-triggered (vec (for [c (:consequences ix) :when (zero? (get-in stats [:consequences (:name c) :triggered] 0))]
                                          (:name c)))
     :consequences-never-fired (vec (for [c (:consequences ix) :when (zero? (get-in stats [:consequences (:name c) :fired] 0))]
                                      (:name c)))
     :edges-never-taken (vec (for [{:keys [attribute from to]} (m/edge-report ix)
                                   :when (not (taken [attribute from to]))]
                               [attribute from to]))
     :obligations-never-owed (vec (for [o (:obligations ix) :when (zero? (get-in stats [:obligations (:name o) :owed] 0))] (:name o)))
     :obligations-never-discharged (vec (for [o (:obligations ix) :when (zero? (get-in stats [:obligations (:name o) :discharged] 0))]
                                          (:name o)))
     :promises-broken (into (sorted-map) (for [[a x] (:promises stats) :when (pos? (:broken x 0))] [a (:broken x)]))}))
