(ns verdict.check
  "Declared operations held against the system that enacts them.

   A SPEC is the vocabulary, the operations and invariants over it, and an
   ADAPTER: the functions that join the declarations to a system.

     {:init     (fn [] state)                  the system's state before anything
      :step     (fn [state command] result)    run a command: {:state :admitted? :refusal :events}
      :project  (fn [state] world)             the state in the vocabulary's words (`verdict.condition`)
      :enact    (fn [operation input state] command)   an operation as the system's command
      ;; optional
      :consistent? (fn [state events] boolean)  e.g. the state is the fold of every event so far
      :violations  (fn [state] #{name})         the system's own invariant check}

   Each step is checked four ways:

     agreement   the system admits the operation exactly when `requires` holds
     effect      after an admitted operation, `ensures` holds
     invariants  every invariant holds of every entity it is declared on, and
                 says what the system's own `:violations` says (`:invariant/system`)
     consistency `:consistent?` holds

   A TRACE is a vector of steps `{:op name :input value}`, references by id.
   It replays without drawing anything, and it shrinks by deleting steps and
   simplifying inputs while keeping every later step as written. A step whose
   `assumes` does not hold where it is replayed makes the trace invalid: a
   shrink never breaks an actor's promise to find a smaller failure."
  (:require
   [verdict.condition :as c]
   [verdict.coverage :as cov]
   [verdict.generate :as gen]
   [verdict.operation :as op]))

(defn spec
  "A checked spec: throws for any problem `verdict.operation/problems` or
   `verdict.operation/weight-problems` finds. `:weights`, optional, is
   `{operation-name positive-int}`: how much more often a run looks at an
   operation than at one left out (weight 1)."
  [{:keys [vocab operations invariants adapter weights] :as s}]
  (op/check! vocab operations invariants)
  (let [ps (op/weight-problems operations weights)]
    (when (seq ps)
      (throw (ex-info (str (count ps) " problem(s) in the weights") {:problems ps}))))
  (doseq [k [:init :step :project :enact]]
    (when-not (fn? (get adapter k))
      (throw (ex-info (str "the adapter has no " k) {:missing k}))))
  (assoc s ::ops (op/by-name operations)))

(defn- ensure-spec [s] (if (::ops s) s (spec s)))

(defn- invariant-failures
  [{:keys [vocab invariants]} world]
  (vec (for [{:invariant/keys [name on holds system]} invariants
             [id e] (c/members world on)
             :when (not (c/holds? {:vocab vocab :world world} on e (if (nil? holds) true holds)))]
         (cond-> {:invariant name :id id} system (assoc :system system)))))

(defn- invariant-check
  [{:keys [invariants adapter] :as s} world state]
  (let [declared (invariant-failures s world)
        violations (:violations adapter)]
    (cond
      (seq declared) {:kind :invariant :invariant (:invariant (first declared)) :id (:id (first declared))}
      violations
      (let [named (set (keep :invariant/system invariants))
            sys (set (violations state))]
        (when (seq sys)
          (if (some named sys)
            {:kind :system-disagrees :system (vec (sort-by pr-str sys)) :declared []}
            {:kind :system-violation :system (first (sort-by pr-str sys))}))))))

(defn step
  "Run step `st` of trace from system `state`, whose world is `world`.
   Returns `{:state :world :events :admitted? :refusal :requires? :assumes?
   :failure}`; `:failure` is nil when every check passed."
  [{:keys [vocab adapter] ::keys [ops] :as s} state world events {:keys [op input] :as st}]
  (let [o (or (get ops op) (throw (ex-info (str "no operation " op) {:step st})))
        holds? (fn [w before cnd] (gen/condition-holds? vocab o input w before cnd))
        requires? (holds? world nil (:operation/requires o))
        assumes? (holds? world nil (:operation/assumes o))
        cmd ((:enact adapter) o input state)
        {s2 :state :keys [admitted? refusal] new-events :events} ((:step adapter) state cmd)
        admitted? (boolean admitted?)
        w2 (if admitted? (c/indexed ((:project adapter) s2)) world)
        events' (into events new-events)
        base {:state (if admitted? s2 state) :world w2 :events (if admitted? events' events)
              :admitted? admitted? :refusal refusal :requires? requires? :assumes? assumes?}
        failure
        (cond
          (and admitted? (not requires?)) {:kind :agreement :op op :dir :admitted-without-requires}
          (and (not admitted?) requires?) {:kind :agreement :op op :dir :refused-under-requires
                                           :refusal refusal}
          (not admitted?) nil
          (not (holds? w2 world (:operation/ensures o))) {:kind :effect :op op}
          :else (or (invariant-check s w2 s2)
                    (when-let [ok? (:consistent? adapter)]
                      (when-not (ok? s2 events') {:kind :inconsistent :op op}))))]
    (assoc base :failure failure)))

;; ── one case ───────────────────────────────────────────────────────────────

(def defaults
  (merge gen/defaults {:length 60}))

(defn run-case
  "One generated case of up to `:length` steps from `engine`. A step that
   fails a check is recorded with the trace that led to it, and the case goes
   on from the state before it. Returns `{:trace :failures :coverage :state
   :world}`: `:state` and `:world` are where the case ended, so a caller reads
   them rather than replaying the trace.

   `:observe {:init v :step f}` folds every step into the case's `:observed`:
   `(f acc step)`, where `step` is what `step` returns plus the drawn `:op`
   and `:input`, so a milestone passed through and left again is seen too."
  [s engine opts]
  (let [{:keys [vocab operations invariants adapter] :as s} (ensure-spec s)
        opts (merge defaults (select-keys s [:mint :weights]) opts)
        {obs-init :init obs-step :step} (:observe opts)
        state0 ((:init adapter))]
    (loop [i 0, state state0, world (c/indexed ((:project adapter) state0)), events []
           trace [], failures [], coverage cov/empty-coverage, observed obs-init]
      (let [st (when (< i (:length opts)) (gen/draw-step engine vocab world operations opts))]
        (if (nil? st)
          (cond-> {:trace trace :failures failures :coverage coverage :state state :world world}
            obs-step (assoc :observed observed))
          (let [r (step s state world events st)
                coverage (cov/step coverage (:op st) r)
                observed (if obs-step (obs-step observed (merge r (select-keys st [:op :input]))) observed)]
            (if-let [f (:failure r)]
              (recur (inc i) state world events trace
                     (conj failures {:failure f :trace (conj trace st)}) coverage observed)
              (recur (inc i) (:state r) (:world r) (:events r) (conj trace st) failures
                     (cond-> coverage
                       (:admitted? r) (cov/world vocab invariants (:world r)))
                     observed))))))))

;; ── replay and shrink ──────────────────────────────────────────────────────

(defn signature
  "What names a failure across shrinking: its kind and what it is about, not
   where it happened."
  [f]
  (when f (select-keys f [:kind :op :dir :invariant :system])))

(defn replay
  "Trace `trace` run from the system's initial state: `{:failure f}` for the
   first check it fails, `{:invalid step}` when a step breaks its actor's
   `assumes`, or `{:state s}` when it runs to its end."
  [s trace]
  (let [{:keys [adapter] :as s} (ensure-spec s)
        state0 ((:init adapter))]
    (loop [state state0, world (c/indexed ((:project adapter) state0)), events [], [st & more] trace]
      (if (nil? st)
        {:state state}
        (let [r (step s state world events st)]
          (cond
            (not (:assumes? r)) {:invalid st}
            (:failure r) {:failure (:failure r)}
            :else (recur (:state r) (:world r) (:events r) more)))))))

(defn- without-chunks
  [trace ok?]
  (loop [trace trace, size (max 1 (quot (count trace) 2))]
    (let [shorter (some (fn [i]
                          (let [t (into (subvec trace 0 i) (subvec trace (min (count trace) (+ i size))))]
                            (when (ok? t) t)))
                        (range 0 (count trace) size))]
      (cond
        shorter (recur shorter (min size (max 1 (quot (count shorter) 2))))
        (> size 1) (recur trace (quot size 2))
        :else trace))))

(defn- simpler-inputs
  [{:keys [vocab] ::keys [ops]} trace ok?]
  (reduce
   (fn [trace i]
     (let [{:keys [op]} (nth trace i)]
       (reduce (fn [trace {:keys [key schema attribute] :as e}]
                 (let [cur (get-in trace [i :input key])
                       candidates (cond
                                    (op/mint? e) []
                                    (= :reference (:kind attribute)) (if (and (gen/nullable? schema) (some? cur)) [nil] [])
                                    :else [(gen/simplest schema)])]
                   (or (some (fn [v] (when (not= v cur)
                                       (let [t (assoc-in trace [i :input key] v)]
                                         (when (ok? t) t))))
                             candidates)
                       trace)))
               trace (op/entries vocab (get ops op)))))
   trace (range (count trace))))

(defn- renumbered
  "Trace `trace` with each id a step mints made the one it would mint where it
   now stands, and every later reference to it renamed with it, where `ok?`
   still holds: a shrunk trace shows the first ids."
  [{:keys [vocab adapter] ::keys [ops] :as s} trace ok?]
  (let [mint (:mint s gen/mint)
        rename (fn [st entity old fresh]
                 (reduce (fn [st {:keys [key attribute]}]
                           (cond-> st
                             (and (= :reference (:kind attribute)) (= entity (:to attribute))
                                  (= old (get-in st [:input key])))
                             (assoc-in [:input key] fresh)))
                         st (op/entries vocab (get ops (:op st)))))]
    (reduce
     (fn [trace i]
       (let [before (:state (replay s (subvec trace 0 i)))]
         (if (nil? before)
           trace
           (reduce
            (fn [trace {:keys [key schema attribute] :as e}]
              (let [old (get-in trace [i :input key])
                    fresh (when (op/mint? e) (mint ((:project adapter) before) (:to attribute) schema))]
                (if (or (not (op/mint? e)) (= old fresh))
                  trace
                  (let [t (vec (concat (subvec trace 0 i)
                                       [(assoc-in (nth trace i) [:input key] fresh)]
                                       (map #(rename % (:to attribute) old fresh) (subvec trace (inc i)))))]
                    (if (ok? t) t trace)))))
            trace (op/entries vocab (get ops (:op (nth trace i))))))))
     (vec trace) (range (count trace)))))

(defn shrink-by
  "Trace `trace` made as small as it can be while `ok?` still holds of it."
  [s trace ok?]
  (let [s (ensure-spec s)]
    (loop [t (vec trace)]
      (let [t2 (as-> t t (without-chunks t ok?) (simpler-inputs s t ok?) (renumbered s t ok?))]
        (if (= t2 t) t (recur t2))))))

(defn shrink
  "Trace `trace`, which fails with signature `sig`, made as small as it can
   be while it still fails with it."
  [s trace sig]
  (shrink-by s trace #(= sig (signature (:failure (replay s %))))))

;; ── a run ──────────────────────────────────────────────────────────────────

(defn run
  "`:cases` generated cases (default 100) from `:seed`. Every distinct failure
   is shrunk once. Returns `{:cases :failures [{:failure :trace :shrunk}]
   :coverage}`; a run with no failures passed. With `:observe` (see
   `run-case`) it also returns `:observed`, each case's fold in case order."
  [s {:keys [cases seed] :or {cases 100 seed 0} :as opts}]
  (let [s (if (::ops s) s (spec s))
        results (for [i (range cases)]
                  (run-case s (gen/engine (+ seed i)) opts))
        firsts (vals (reduce (fn [m {:keys [failure] :as f}]
                               (let [k (signature failure)]
                                 (cond-> m (not (contains? m k)) (assoc k f))))
                             (sorted-map-by #(compare (pr-str %1) (pr-str %2)))
                             (mapcat :failures results)))]
    (cond-> {:cases cases
             :failures (vec (for [{:keys [failure trace]} firsts]
                              {:failure failure :trace trace
                               :shrunk (shrink s trace (signature failure))}))
             :coverage (reduce cov/merge-coverage cov/empty-coverage (map :coverage results))}
      (:observe opts) (assoc :observed (mapv :observed results)))))
