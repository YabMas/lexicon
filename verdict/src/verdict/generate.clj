(ns verdict.generate
  "Steps drawn from the world as it stands. An action's input is drawn param
   by param from its domain: `[:ref e]` an id the world holds, `[:maybe-ref
   e]` the same or nil, `[:mint e]` a fresh id, `[:refs e]` none, one or a few
   of them, `[:pairs e]` pairs of them, `[:one-of attribute]` a value the world
   holds for it, `[:schema s]` a value Malli generates (an enumeration is
   picked uniformly).

   GUIDED: a step mostly wants an admitted input, so the reference params are
   searched, candidates in random order, for a combination the action admits;
   `:refuse-pct` percent of steps want a refused one instead, for a reason
   picked uniformly among those the candidates are refused for. An actor's
   promise (`:assumes`) is always honoured. A step is drawn from what is owed
   (`verdict.model/owed`) `:owed-pct` percent of the time, and an action is
   otherwise picked in proportion to its weight.

   The source of randomness is an ENGINE, `{:pick (fn [n]) :seed (fn [])}`:
   `pick` answers 0..n-1 and `seed` a long for Malli. `engine` builds one over
   test.check's splittable random; any other is a map of the same two
   functions."
  (:require
   [clojure.test.check.random :as random]
   [malli.core :as mc]
   [malli.generator :as mg]
   [verdict.model :as m]
   [verdict.query :as q]))

(defn engine
  "An engine over seed `seed`."
  [seed]
  (let [r (atom (random/make-random seed))
        next! (fn [] (let [[a b] (random/split @r)] (reset! r b) (random/rand-long a)))]
    {:pick (fn [n] (if (pos? n) (mod (next!) n) 0))
     :seed next!}))

(defn chance? [{:keys [pick]} pct] (< (pick 100) pct))

(defn shuffled
  "`xs` in an order `engine` picks."
  [{:keys [pick]} xs]
  (loop [v (vec xs) i (dec (count v))]
    (if (pos? i)
      (let [j (pick (inc i))]
        (recur (assoc v i (nth v j) j (nth v i)) (dec i)))
      v)))

(defn- base-type [s]
  (let [s (mc/schema s)]
    (if (= :maybe (mc/type s)) (recur (first (mc/children s))) (mc/type s))))

(defn mint
  "A fresh id of entity `e` in `world`, by the schema of its id key: the next
   integer for an integer id, `<e>-<n>` for a string, `:<e>-<n>` for a
   keyword."
  [ix world e]
  (let [taken (set (keys (get world e)))
        s (get-in ix [:attrs (keyword (name e) "id") :schema] :string)]
    (case (base-type s)
      (:int int? pos-int? nat-int?) (first (remove taken (iterate inc 1)))
      (:keyword keyword?) (first (remove taken (map #(keyword (str (name e) "-" %)) (range))))
      (first (remove taken (map #(str (name e) "-" %) (range)))))))

(def ^:private gen-cache (atom {}))

(defn draw-value
  "A value of schema `s`, a form over the domain's registry."
  [{:keys [pick seed] :as engine} ix s]
  (let [form (mc/form (mc/deref-all (mc/schema s {:registry (:registry ix)})))]
    (cond
      (and (vector? form) (= :enum (first form)))
      (let [xs (vec (remove map? (rest form)))] (nth xs (pick (count xs))))
      (and (vector? form) (= :maybe (first form)))
      (when-not (chance? engine 25) (draw-value engine ix (second form)))
      :else (let [g (or (get @gen-cache [(:registry ix) s])
                        (let [g (mg/generator s {:registry (:registry ix)})]
                          (swap! gen-cache assoc [(:registry ix) s] g) g))]
              (mg/generate g {:seed (seed) :size 8})))))

(defn- ref-domain
  "The values an enumerated param ranges over."
  [world [tag x]]
  (case tag
    :one-of (sort-by pr-str (distinct (for [[_ e] (get world (q/kind-of x)) v (q/values-of (get e x))] v)))
    (let [ids (sort-by pr-str (keys (get world x)))]
      (case tag
        :ref ids
        :maybe-ref (cons nil ids)
        ;; none, one, or two of them: a set of two is where a rule about several is first decided
        :refs (concat [#{}] (map hash-set ids)
                      (when (<= (count ids) 12) (for [[i a] (map-indexed vector ids), b (drop (inc i) ids)] #{a b})))))))

(defn- draw-pairs [{:keys [pick]} world [_ kind {:keys [max] :or {max 3}}]]
  (let [ids (vec (sort-by pr-str (keys (get world kind))))]
    (if (empty? ids)
      []
      (vec (repeatedly (pick (inc max)) (fn [] [(nth ids (pick (count ids))) (nth ids (pick (count ids)))]))))))

(defn fill-missing
  "`input` with every param of action `a` it does not name drawn."
  [engine ix world a input]
  (reduce (fn [in [k _ [tag x :as d]]]
            (if (contains? in k)
              in
              (assoc in k (case tag
                            :mint (mint ix world x)
                            :schema (draw-value engine ix x)
                            :pairs (draw-pairs engine world d)
                            (let [dom (vec (ref-domain world d))]
                              (when (seq dom) (nth dom ((:pick engine) (count dom)))))))))
          input (:input a)))

(defn- product [doms] (reduce (fn [acc d] (for [xs acc, x d] (conj xs x))) [[]] doms))

(defn candidates
  "Inputs for action `a` in `world`, at most `n`, in random order: scalars
   drawn once, the reference params ranging over their domains."
  [engine ix world a n]
  (let [params (:input a)
        fixed (into {} (for [[k _ [tag x :as d]] params :when (#{:mint :schema :pairs} tag)]
                         [k (case tag :mint (mint ix world x) :pairs (draw-pairs engine world d) (draw-value engine ix x))]))
        refs (for [[k _ d] params :when (#{:ref :maybe-ref :refs :one-of} (first d))] [k (ref-domain world d)])
        size (reduce * 1 (map (comp count second) refs))]
    (when (pos? size)
      (let [tuples (if (<= size 256)
                     (shuffled engine (product (map second refs)))
                     (repeatedly n (fn [] (mapv #(nth % ((:pick engine) (count %))) (map second refs)))))]
        (for [t (take n tuples)] (into fixed (map vector (map first refs) t)))))))

(defn- weighted [{:keys [pick]} names weights]
  (let [ws (mapv #(get weights % 1) names)
        x (pick (reduce + ws))]
    (loop [i 0 acc 0]
      (let [acc (+ acc (nth ws i))]
        (if (or (< x acc) (= i (dec (count names)))) (nth names i) (recur (inc i) acc))))))

(def defaults
  "`:refuse-pct` of steps look for a refused input; each look tries up to
   `:tries` actions and `:per-action` inputs of each; `:owed-pct` of steps are
   drawn from what is owed; `:weights` `{action positive-int}`.
   `:explore-pct` of steps look first for a step that reaches something the
   run has not (see `step-keys`), admitting up to `:explore-admissions`
   inputs and executing up to `:explore-executes` of them on the model.
   `:owed-spread` lets each case draw its own `:owed-pct` (`case-profile`)."
  {:refuse-pct 10 :tries 12 :per-action 40 :weights {} :owed-pct 50
   :explore-pct 25 :explore-admissions 60 :explore-executes 6 :owed-spread true})

(defn case-profile
  "`opts` for one case. With `:owed-spread`, the case draws its own
   `:owed-pct`, uniformly from 0 to twice the one given (at most 100): a case
   that seldom discharges what is owed lets obligations pile up, so a hold
   lands while a call waits or two calls wait at once; a case that discharges
   at once reaches what follows each discharge."
  [opts engine]
  (if (and (:owed-spread opts) (pos? (:owed-pct opts 0)))
    (assoc opts :owed-pct ((:pick engine) (inc (min 100 (* 2 (:owed-pct opts))))))
    opts))

;; ── novelty ─────────────────────────────────────────────────────────────────
;;
;; A run keeps SEEN, the set of coverage keys its steps have reached. A key is
;; what a step reached, read off its admission, its execution and the world it
;; left: an action admitted, refused for a reason, taken in a named outcome or
;; with a set of none, one or several; a lifecycle edge taken; a consequence
;; fired; and of the world, how many entities stand in each lifecycle state
;; (one, or several) and how many a stored reference to many holds. A rare
;; path is one whose keys are unseen, and an exploring step looks for one
;; step that reaches an unseen key: two calls waiting at once, a set of two
;; bound by one ask, an order packed twice. The keys are finite for a domain,
;; so once a run has seen what it can reach, exploring stops costing anything
;; but the look.

(defn- size-class [n] (if (<= n 1) n 2))

(defn admission-keys
  "The keys action `an`'s admission `adm` of `input` reaches."
  [ix an input adm]
  (if (:admitted? adm)
    (cond-> [[:admitted an]]
      (:case adm) (conj [:case an (:case adm)])
      true (into (for [[k _ [tag]] (:input (m/action-of ix an)) :when (= :refs tag)]
                   [:refs an k (size-class (count (get input k)))])))
    [[:refused an (:reason adm)]]))

(defn execution-keys
  "The keys an execution (`verdict.model/execute`) reaches: the edges it took
   and the consequences it fired."
  [exec]
  (concat (for [rec (:trace exec), [a _ f t] (:edges rec)] [:edge a f t])
          (for [[c {:keys [bindings]}] (:fired exec) :when (pos? bindings)] [:fired c])))

(def ^:private to-one-cache (atom {}))

(defn- to-one-refs
  "The to-one references of entity kind `k`, in declared order."
  [ix k]
  (or (get @to-one-cache [ix k])
      (let [rs (vec (sort (for [[a d] (:attrs ix) :when (and (= :ref (:kind d)) (= k (q/kind-of a)))] a)))]
        (swap! to-one-cache assoc [ix k] rs)
        rs)))

(defn world-keys
  "The keys a world reaches: per lifecycle state, and per which of its to-one
   references an entity holds (a unit's job is not a conductor's), whether one
   entity or several stand in it; per stored reference to many, whether an
   entity holds one or several."
  [ix world]
  (concat
   (for [[a _] (:lifecycles ix)
         :let [k (q/kind-of a) rs (to-one-refs ix k)]
         [[st held] n] (frequencies (for [[_ e] (get world k) :let [v (get e a)] :when (some? v)]
                                      [v (filterv #(some? (get e %)) rs)]))]
     [:state a st held (size-class n)])
   ;; and which of them stand together, among the states not terminal: a call waiting while
   ;; another unit's job runs is where two calls waiting at once is one step away
   (for [[a lc] (:lifecycles ix)
         :let [k (q/kind-of a) rs (to-one-refs ix k)
               together (frequencies (for [[_ e] (get world k) :let [v (get e a)]
                                           :when (and (some? v) (not (contains? (:terminal lc) v)))]
                                       [v (filterv #(some? (get e %)) rs)]))]
         :when (< 1 (count together))]
     [:together a (vec (sort-by pr-str (for [[sh n] together] (conj sh (size-class n)))))])
   (distinct (for [[a d] (:attrs ix) :when (= :refs (:kind d))
                   [_ e] (get world (q/kind-of a))
                   :let [n (count (q/values-of (get e a)))] :when (pos? n)]
               [:holds a (size-class n)]))))

(defn step-keys
  "Every key a step reached: its admission's, and when the model executed it,
   the execution's and the world's it left (`world`, the system's after the
   step when there is one)."
  [ix {:keys [action input]} adm exec world]
  (concat (admission-keys ix action input adm)
          (when exec (execution-keys exec))
          (when world (world-keys ix world))))

(defn- possible-admission-keys
  "Every admission key action `a` could reach, so an action whose every one is
   seen is not looked at again."
  [ix a]
  (let [an (:name a)
        reqs (fn [calls] (for [[nm] (m/expand ix calls)] (get-in ix [:requirements nm :refusal])))]
    (set (concat [[:admitted an]]
                 (for [c (:cases a)] [:case an (:case c)])
                 (for [[k _ [tag]] (:input a) :when (= :refs tag), n [0 1 2]] [:refs an k n])
                 (for [r (distinct (concat [(:refusal a)] (reqs (:requires a)) (mapcat #(reqs (:requires %)) (:cases a))))
                       :when r]
                   [:refused an r])))))

(def ^:private possible-cache (atom {}))

(defn- possible [ix a]
  (or (get @possible-cache [ix (:name a)])
      (let [ks (possible-admission-keys ix a)] (swap! possible-cache assoc [ix (:name a)] ks) ks)))

(defn- possible-execution-keys
  "Every execution key action `a` could reach of itself: the lifecycle edges
   its moves name, and the consequences that wait for it to complete or for
   a state it moves an entity into."
  [ix a]
  (let [moves (for [mv (cons (:moves a) (map :moves (:cases a))) :when mv
                    [_ m] mv [attr ft] m :when (vector? ft)
                    :let [[f t] ft]
                    f (if (set? f) f [f]) t (if (set? t) t [t])]
                [attr f t])]
    (set (concat (for [[attr f t] moves] [:edge attr f t])
                 (for [c (:consequences ix)
                       :let [[w x y z] (:when c)]
                       :when (case w
                               :completed (= x (:name a))
                               :becomes (some (fn [[attr _ t]] (and (= attr y) (if (set? z) (contains? z t) (= z t)))) moves)
                               false)]
                   [:fired (:name c)])))))

(def ^:private possible-execution-cache (atom {}))

(defn- possible-execution [ix a]
  (or (get @possible-execution-cache [ix (:name a)])
      (let [ks (possible-execution-keys ix a)] (swap! possible-execution-cache assoc [ix (:name a)] ks) ks)))

(defn novelty-weight
  "How far an unseen key reaches: a state several entities stand in at once
   is the rarest a step can reach, and what is reachable only from there is
   rarer still, so it weighs most; which states stand together least."
  [k]
  (case (first k)
    :state (if (= 2 (peek k)) 4 2)
    :together 1
    2))

(declare grow)

(defn explore
  "A step for `world` that reaches a key not in `seen`, or nil. The actions
   whose admission keys are not all seen are looked at first: their inputs
   are admitted, in random order, up to `:explore-admissions` shared among
   them, and the first reaching an unseen admission key is the step. Failing
   that, one admitted input of each action, up to `:explore-executes` in
   all, is executed on the model, the actions that could take an edge or
   fire a consequence not yet seen first, and the one whose execution and
   world reach the most unseen keys (`novelty-weight`) is the step. An
   actor's promise is honoured."
  [engine ix world names seen {:keys [explore-admissions explore-executes]}]
  (let [unseen (fn [ks] (reduce + 0 (map novelty-weight (remove seen (distinct ks)))))
        admitter (fn [budget]
                   (fn [an input]
                     (when (pos? @budget)
                       (swap! budget dec)
                       (let [adm (m/admission ix world an input)]
                         (when (:assumes? adm) adm)))))
        order (shuffled engine names)
        open (filter #(not (every? seen (possible ix (m/action-of ix %)))) order)
        admit (admitter (atom explore-admissions))
        each (max 4 (quot explore-admissions (max 1 (count open))))]
    (or (some (fn [an]
                (some (fn [input]
                        (when-let [adm (admit an input)]
                          ;; grown as a drawn input is, so a set of several is looked at too
                          (let [grown (if (:admitted? adm) (grow engine ix world (m/action-of ix an) input) input)
                                adm (if (= grown input) adm (m/admission ix world an grown))]
                            (when (pos? (unseen (admission-keys ix an grown adm))) {:action an :input grown}))))
                      (candidates engine ix world (m/action-of ix an) each)))
              open)
        (let [admit (admitter (atom (* 4 explore-executes)))
              ;; the actions that could take an edge or fire a consequence not yet seen go first
              fresh? #(not (every? seen (possible-execution ix (m/action-of ix %))))]
          (some->> (for [an (concat (filter fresh? order) (remove fresh? order))
                         :let [input (some (fn [input] (when (:admitted? (admit an input)) input))
                                           (candidates engine ix world (m/action-of ix an) 4))]
                         :when input]
                     {:action an :input input})
                   (take explore-executes)
                   (keep (fn [{:keys [action input] :as st}]
                           (let [exec (m/execute ix world action input)
                                 n (unseen (concat (execution-keys exec) (world-keys ix (:world exec))))]
                             (when (pos? n) [n st]))))
                   seq
                   (reduce (fn [[bn :as best] [n :as x]] (if (> n bn) x best)))
                   second)))))

(defn- grow
  "An admitted input with its `[:refs e {:max n}]` params grown, half the
   time, while it stays admitted."
  [engine ix world a input]
  (reduce (fn [input [k _ [tag kind {:keys [max] :or {max 3}}]]]
            (if (and (= :refs tag) (<= 1 (count (get input k)) 2) (chance? engine 50))
              (let [target (+ 2 ((:pick engine) (dec max)))]
                (reduce (fn [input id]
                          (if (>= (count (get input k)) target)
                            (reduced input)
                            (let [in' (update input k conj id)]
                              (if (:admitted? (m/admission ix world (:name a) in')) in' input))))
                        input
                        (shuffled engine (remove (set (get input k)) (sort-by pr-str (keys (get world kind)))))))
              input))
          input (:input a)))

(declare draw-drawn)

(defn draw-step
  "A step `{:action :input}` for `world`, or nil; an owed step also names its
   `:obligation`. `:actions` restricts the actions drawn. Given `:seen`, the
   keys the run has reached, `:explore-pct` of steps are first looked for by
   `explore`."
  [engine ix world opts]
  (let [{:keys [actions explore-pct seen] :as opts} (merge defaults opts)
        names (vec (or actions (:action-order ix)))
        novel (when (and seen (pos? explore-pct) (chance? engine explore-pct))
                (explore engine ix world names seen opts))]
    (or novel (draw-drawn engine ix world names opts))))

(defn- draw-drawn
  [engine ix world names {:keys [refuse-pct tries per-action weights owed-pct]}]
  (let [owed (when (pos? owed-pct)
               (seq (filter #(and (some #{(:action %)} names)
                                  (:assumes? (m/admission ix world (:action %) (:input %))))
                            (m/owed ix world {:fill (fn [an input] (fill-missing engine ix world (m/action-of ix an) input))}))))]
    (if (and owed (chance? engine owed-pct))
      (let [o (nth (vec owed) ((:pick engine) (count owed)))] (select-keys o [:action :input :obligation]))
      (let [want-admit? (not (chance? engine refuse-pct))]
        ;; an action with no candidate at all (nothing it could name yet) is dropped from the draw
        (loop [i 0 fallback nil names names]
          (if (or (>= i tries) (empty? names))
            fallback
            (let [an (weighted engine names weights)
                  a (m/action-of ix an)
                  cands (candidates engine ix world a per-action)
                  found (if want-admit?
                          (reduce (fn [fb input]
                                    (let [adm (m/admission ix world an input)]
                                      (cond (not (:assumes? adm)) fb
                                            (:admitted? adm) (reduced {:hit {:action an :input input}})
                                            :else (or fb {:fb {:action an :input input}}))))
                                  nil cands)
                          ;; a refused input: a reason picked uniformly among those the candidates
                          ;; are refused for, so a rarer refusal is reached as often as a common one
                          (let [adms (for [input cands :let [adm (m/admission ix world an input)]
                                           :when (:assumes? adm)]
                                       [input adm])
                                by-reason (group-by (comp :reason second) (remove (comp :admitted? second) adms))
                                reasons (sort-by pr-str (keys by-reason))]
                            (cond (seq reasons)
                                  (let [xs (get by-reason (nth reasons ((:pick engine) (count reasons))))]
                                    {:hit {:action an :input (first (nth xs ((:pick engine) (count xs))))}})
                                  (seq adms) {:fb {:action an :input (ffirst adms)}})))]
              (if-let [hit (:hit found)]
                (if (and want-admit? (some #(= :refs (first (nth % 2))) (:input a)))
                  (update hit :input #(grow engine ix world a %))
                  hit)
                (recur (inc i) (or fallback (:fb found))
                       (if (seq cands) names (vec (remove #{an} names))))))))))))
