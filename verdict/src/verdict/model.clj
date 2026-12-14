(ns verdict.model
  "A Lexicon domain executed: its actions admitted and carried out into a
   predicted world, the consequences they set off, what is owed, the
   invariants (declared, and compiled from multiplicity), the world diff up to
   renaming of created ids, and the problems readable from the declarations
   alone.

   The declarations are Lexicon's (`lexicon.core/domain`), read back through
   `describe-domain`; this namespace gives them their meaning. A condition is
   a vector of Datalog clauses (`verdict.query`).

   An INDEX is what everything here takes: `(index domain opts)`, where `opts`
   is

     {:time    {:id \"clock\" :steps [5 20 60]}  ; optional: the clock entity and how far it moves
      :compare {:kinds #{..} :ignore #{attr ..} :opaque {attr schema-or-nil}}}

   With `:time`, the index has the action `:time/passes` of a domain with a
   `:clock`: it moves the clock attribute of entity `:id` forward by one of
   `:steps` (`:attr` names another attribute), and a consequence
   triggered by `[:passes ?e attr]` fires for each entity whose `attr` the
   clock passed."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as mc]
   [verdict.query :as q]))

;; ── index ───────────────────────────────────────────────────────────────────

(defn- by-name [xs] (into {} (map (juxt :name identity)) xs))

(defn clock-action
  "The step that makes time pass (see the namespace)."
  [{:keys [attr id steps]}]
  {:name :time/passes
   :doc "Time passes."
   :by :time
   :input [[:by '?by [:schema (into [:enum] (or steps [1 5 20]))]]]
   :where [[id attr '?t0] '[(+ ?t0 ?by) ?t1]]
   :effects [[:set id attr '?t1]]
   :enacts {:clock attr}})

(defn query->rules
  "A query as Datomic-style rule definitions, one per case."
  [{:keys [name params where cases]}]
  (vec (for [c (or (seq cases) [{:where where}])]
         (into [(apply list name params)] (:where c)))))

(declare multiplicity-invariants)

(defn- declared-invariant
  [{:keys [name doc about violation system entity]}]
  (let [[v kind] about]
    {:name name :doc doc :system system :entity entity :about kind
     :find [v]
     :where (into [[v (keyword (clojure.core/name kind) "id") '_]] violation)}))

(defn index
  "Domain `domain` (a `lexicon.core/domain`) indexed for execution; `opts` as
   the namespace says."
  ([domain] (index domain {}))
  ([domain {:keys [time compare]}]
   (let [d (lexicon/describe-domain domain)
         vocab (lexicon/vocabulary-of domain)
         described (:vocabulary d)
         attrs (into {} (for [[_ {:keys [attributes]}] (concat (:entities described) (:values described))
                              a attributes]
                          [(:key a) a]))
         time (when time (merge {:attr (:clock d)} time))
         actions (cond-> (vec (:actions d)) time (conj (clock-action time)))
         consequences (vec (:consequences d))]
     {:domain d
      :vocab vocab
      :time time
      :attrs attrs
      :entities (set (keys (:entities described)))
      :rules (q/compile-rules (mapcat query->rules (:queries d)))
      :queries (by-name (:queries d))
      :requirements (by-name (:requirements d))
      :actions (by-name actions)
      :action-order (mapv :name actions)
      :consequences consequences
      :obligations (vec (:obligations d))
      :lifecycles (into {} (for [[k a] attrs :when (:lifecycle a)] [k (:lifecycle a)]))
      :invariants (into (mapv declared-invariant (:invariants d)) (multiplicity-invariants attrs))
      :derived (vec (for [[k a] attrs :when (:query a)] {:attr k :query (:query a)}))
      :promises (into {} (for [ac (:actors d), [an p] (:assumes ac)] [an (assoc p :actor (:name ac))]))
      :registry (merge (mc/default-schemas) (lexicon/registry vocab) (:values d))
      :compare {:kinds (set (or (:kinds compare) (keys (:entities described))))
                :ignore (set (:ignore compare))
                :opaque (let [o (:opaque compare)] (if (map? o) o (zipmap o (repeat nil))))}
      :passes-attrs (vec (distinct (for [c consequences :let [[k _ a] (:when c)] :when (= :passes k)] a)))})))

(defn ctx [ix world] {:world world :rules (:rules ix)})

(defn action-of [ix nm] (or (get-in ix [:actions nm]) (throw (ex-info (str "no action " nm) {:action nm}))))

;; ── requirements ───────────────────────────────────────────────────────────

(defn expand
  "Requirement calls `calls` with every group (`:all`) spelled out in order.
   A member of a group is called with the group's arguments its own
   parameters name."
  [ix calls]
  (vec (mapcat (fn [[nm & args :as call]]
                 (let [r (get-in ix [:requirements nm])]
                   (if-let [members (:all r)]
                     (let [by-param (zipmap (:params r) args)]
                       (expand ix (for [m members
                                        :let [mr (get-in ix [:requirements m])]]
                                    (apply list m (map #(get by-param % %) (:params mr))))))
                     [call])))
               calls)))

(defn- requirement-check
  [ix world b [nm & args]]
  (let [r (or (get-in ix [:requirements nm]) (throw (ex-info (str "no requirement " nm) {:requirement nm})))
        bound? (every? #(or (not (q/lvar? %)) (contains? b %)) args)]
    {:requirement nm :reason (:refusal r)
     :passed? (if bound?
                (q/holds? (ctx ix world) (:holds r) (zipmap (:params r) (map #(q/subst b %) args)))
                :unknown)}))

;; ── lifecycles and moves ───────────────────────────────────────────────────

(defn move-pairs [mv] (if (set? mv) (sort-by pr-str mv) [mv]))
(defn- in-state? [from st] (cond (q/lvar? from) true (set? from) (contains? from st) :else (= from st)))
(defn edge? [lc from to] (contains? (get-in lc [:edges from]) to))

(defn moves->effects [moves]
  (vec (for [[e am] moves, [a mv] am] [:move e a mv])))

(defn- lifecycles-of-kind [ix k]
  (for [[a lc] (:lifecycles ix) :when (= k (q/kind-of a))] [a lc]))

;; ── named outcomes ─────────────────────────────────────────────────────────

(defn variant
  "Action `a` taken in its case `c`: the action's moves and effects with the
   case's after them, and the case's requirements after the action's."
  [a c]
  (-> (dissoc a :cases)
      (assoc :case (:case c)
             :requires (into (vec (:requires a)) (:requires c))
             :moves (merge-with merge (:moves a) (:moves c))
             :effects (into (vec (:effects a)) (:effects c)))))

;; ── effects ─────────────────────────────────────────────────────────────────

(defn- absent? [v] (or (nil? v) (and (coll? v) (not (map? v)) (empty? v))))

(defn- write [acc world kind id a v]
  (let [old (get-in world [kind id a])
        world (if (absent? v) (update-in world [kind id] dissoc a) (assoc-in world [kind id a] v))]
    [(update acc :writes conj [kind id a old v]) world]))

(defn fresh-id
  "An id for an entity of `kind` the model creates without being given one
   (the system chooses it): `<kind>*<n>`, free in `before` and `world`. The
   world diff matches it to the system's id by content."
  [before world kind]
  (first (remove #(or (get-in before [kind %]) (get-in world [kind %]))
                 (map #(str (name kind) "*" %) (range)))))

(declare apply-effects)

(defn- apply-effect
  "One effect under binding `b`: queries read `before`, writes go to `world`."
  [ix before b [acc world] [op & args :as eff]]
  (let [sub #(q/subst b %)
        problem (fn [p] [(update acc :problems conj (assoc p :effect eff)) world])]
    (case op
      :set (let [[e a v] args, id (sub e), kind (q/kind-of a)]
             (if (get-in world [kind id])
               (write acc world kind id a (sub v))
               (problem {:problem :set-on-missing-entity :entity [kind id]})))
      :retract (let [[e a] args, id (sub e), kind (q/kind-of a)]
                 (if (get-in world [kind id]) (write acc world kind id a nil) [acc world]))
      :add (let [[e a v] args, id (sub e), kind (q/kind-of a), cur (get-in world [kind id a])]
             (if (get-in world [kind id])
               (write acc world kind id a (into (if (set? cur) cur (set (q/values-of cur))) [(sub v)]))
               (problem {:problem :set-on-missing-entity :entity [kind id]})))
      :remove (let [[e a v] args, id (sub e), kind (q/kind-of a), cur (get-in world [kind id a]), x (sub v)]
                (if (get-in world [kind id])
                  (write acc world kind id a (into (empty (if (coll? cur) cur #{})) (remove #(= x %) (q/values-of cur))))
                  [acc world]))
      :create (let [[e kind attrs] args
                    fresh? (or (q/blank? e) (and (q/lvar? e) (not (contains? b e))))
                    id (if fresh? (fresh-id before world kind) (sub e))
                    b (cond-> b (and fresh? (q/lvar? e)) (assoc e id))
                    acc (cond-> acc (and fresh? (q/lvar? e)) (assoc-in [:minted e] id))]
                (if (get-in world [kind id])
                  (problem {:problem :create-existing :entity [kind id]})
                  [(update acc :created conj [kind id])
                   (assoc-in world [kind id]
                             (into {(keyword (name kind) "id") id}
                                   (remove (comp absent? val))
                                   (q/subst b attrs)))]))
      :delete (let [[e kind] args, id (sub e)]
                (if (get-in world [kind id])
                  [(update acc :deleted conj [kind id]) (update world kind dissoc id)]
                  [acc world]))
      :move (let [[e a mv] args, id (sub e), kind (q/kind-of a)
                  st (get-in before [kind id a])
                  pair (some (fn [[f t]] (when (in-state? f st) [f t])) (move-pairs mv))]
              (cond
                (nil? (get-in before [kind id])) (problem {:problem :move-on-missing-entity :entity [kind id]})
                (nil? pair) (problem {:problem :move-from-mismatch :attribute a :entity id :state st})
                :else (let [to (sub (second pair))
                            [acc w] (write acc world kind id a to)]
                        [(update acc :moved conj [a id st to]) w])))
      (:for-each :when) (let [[cls & effs] args]
                          (reduce (fn [aw b'] (apply-effects ix before b' aw effs))
                                  [acc world]
                                  (q/q (ctx ix before) cls b)))
      (throw (ex-info (str "unknown effect " (pr-str eff)) {:effect eff})))))

(defn apply-effects
  "`effects` in order under `b`. An id a `[:create ?new ..]` minted (its
   variable unbound) is bound for the effects after it."
  [ix before b [acc0 :as aw] effects]
  (let [outer (:minted acc0)
        [acc w] (reduce (fn [[acc :as aw] e] (apply-effect ix before (merge (:minted acc) b) aw e)) aw effects)]
    [(assoc acc :minted outer) w]))

;; ── one step's record: what changed, the events it makes ───────────────────

(defn- step-record
  [ix world by kind b effects trigger-event]
  (let [acc0 {:writes [] :created [] :deleted [] :problems [] :moved []}
        [acc w] (apply-effects ix world b [acc0 world] effects)
        created (set (:created acc))
        touched (set (concat (map (fn [[k id]] [k id]) (:writes acc)) (:created acc)))
        changes (for [[k id] touched
                      [a _] (lifecycles-of-kind ix k)
                      :let [s0 (get-in world [k id a]) s1 (get-in w [k id a])]
                      :when (and (get-in w [k id]) (get-in world [k id]) (not (created [k id])) (not= s0 s1))]
                  [a id s0 s1])
        not-initial (for [[k id] created, [a lc] (lifecycles-of-kind ix k)
                          :let [s (get-in w [k id a])]
                          :when (and (get-in w [k id]) (not (contains? (:initial lc) s)))]
                      {:problem :not-initial :attribute a :entity id :state s})
        off-edge (for [[a id f t] changes :when (not (edge? (get-in ix [:lifecycles a]) f t))]
                   {:problem :off-edge :attribute a :entity id :from f :to t})
        ;; a move that leaves its entity where it was is an edge taken, though it sets nothing off
        self-moves (distinct (for [[a id st to] (:moved acc) :when (= st to)] [a id st st]))
        clock (get-in ix [:time :attr])
        passes (for [[_ _ a old new] (:writes acc)
                     :when (and clock (= a clock) (number? old) (number? new) (< old new))
                     pa (:passes-attrs ix)
                     [id e] (sort-by (comp pr-str key) (get w (q/kind-of pa)))
                     v (q/values-of (get e pa))
                     :when (and (number? v) (< old v) (<= v new))]
                 {:event :passes :attr pa :id id})
        events (concat (when trigger-event [trigger-event])
                       (for [[a id _ t] changes] {:event :becomes :attr a :id id :to t})
                       (for [[k id] (:created acc)] {:event :created :kind k :id id})
                       (distinct passes))]
    {:world w
     :record {:by by :kind kind :binding b :writes (:writes acc) :created (:created acc)
              :deleted (:deleted acc) :edges (vec (concat changes self-moves))
              :problems (vec (concat (:problems acc) not-initial off-edge))}
     :events (vec events)}))

;; ── admission ───────────────────────────────────────────────────────────────

(defn input-binding
  "Action `a`'s input as a binding of its variables. A key the input leaves
   out binds nil (no fact)."
  [a input]
  (into {} (for [[k v _] (:input a)] [v (get input k)])))

(defn- moves-ok? [ix world b moves]
  (every? (fn [[e am]]
            (every? (fn [[a mv]]
                      (let [id (get b e) kind (q/kind-of a)]
                        (and (get-in world [kind id])
                             (let [st (get-in world [kind id a])]
                               (some (fn [[f _]] (in-state? f st)) (move-pairs mv))))))
                    am))
          moves))

(defn admission
  "Whether `action` with `input` is admitted in `world`, and why not.

   The checks run in the order the system is held to: the guard (`:where`)
   binds, the action's requirements in the order declared, a named outcome
   whose `:where` binds (for an action with `:cases`), that case's
   requirements, then every move starts from a state it declares. Returns

     {:admitted? :binding :checks [{:check :passed? :reason} ..]
      :reason   the reason of the first check that failed, nil when it has none
      :exact?   whether every check before that one is decided, so the
                system's reason must be `:reason`
      :case :variant :ambiguous? :assumes?}

   `:assumes?` is whether the actor's promise holds; `:ambiguous?` whether the
   guard bound more than once (it must bind uniquely)."
  [ix world action input]
  (let [a (action-of ix action)
        b0 (input-binding a input)
        c (ctx ix world)
        promise (get-in ix [:promises action :holds])
        assumes? (or (nil? promise) (q/holds? c promise b0))
        bs (q/q c (vec (:where a)) b0)
        b1 (first bs)
        reqs (fn [b calls] (mapv #(-> (requirement-check ix world b %) (assoc :check (first %))) (expand ix calls)))
        where-check {:check :where :passed? (some? b1) :reason (:refusal a)}
        a-reqs (reqs (or b1 b0) (:requires a))
        [v b2 case-check] (if-let [cs (seq (:cases a))]
                            (if-let [[c' b'] (when b1 (some (fn [cs] (when-let [b' (first (q/q c (vec (:where cs)) b1))] [cs b']))
                                                            cs))]
                              [(variant a c') b' {:check :case :passed? true :case (:case c')}]
                              [nil b1 {:check :case :passed? (if b1 false :unknown) :reason (:refusal a)}])
                            [a b1 nil])
        case-reqs (when (and v (:cases a)) (reqs b2 (drop (count (:requires a)) (:requires v))))
        moves-check {:check :moves
                     :passed? (cond (nil? b2) :unknown (nil? v) :unknown :else (boolean (moves-ok? ix world b2 (:moves v))))
                     :reason (:refusal a)}
        checks (vec (concat [where-check] a-reqs (when case-check [case-check]) case-reqs [moves-check]))
        first-bad (first (remove #(true? (:passed? %)) checks))
        admitted? (nil? first-bad)]
    (cond-> {:admitted? admitted?
             :binding (or b2 b1 b0)
             :checks checks
             :assumes? assumes?
             :ambiguous? (> (count bs) 1)}
      (not admitted?) (assoc :reason (:reason first-bad)
                             :exact? (and (false? (:passed? first-bad)) (some? (:reason first-bad))))
      (:case v) (assoc :case (:case v))
      v (assoc :variant v))))

;; ── execution: an action and the consequences it sets off ─────────────────

(defn- match-trigger
  [t ev]
  (let [[kind & args] t]
    (case kind
      :completed (let [[nm pat] args]
                   (when (and (= :completed (:event ev)) (= nm (:name ev)))
                     (reduce (fn [b [k term]]
                               (let [v (if (keyword? k) (get-in ev [:input k]) (get-in ev [:binding k]))]
                                 (cond (q/lvar? term) (if (and (contains? b term) (not= (get b term) v)) (reduced nil) (assoc b term v))
                                       (= term v) b
                                       :else (reduced nil))))
                             {} pat)))
      :becomes (let [[e a st] args]
                 (when (and (= :becomes (:event ev)) (= a (:attr ev))
                            (if (set? st) (contains? st (:to ev)) (= st (:to ev))))
                   {e (:id ev)}))
      :passes (let [[e a] args]
                (when (and (= :passes (:event ev)) (= a (:attr ev))) {e (:id ev)}))
      :created (let [[e k] args]
                 (when (and (= :created (:event ev)) (= k (:kind ev))) {e (:id ev)}))
      nil)))

(defn- consequences-for
  "Every consequence the events of one step set off, whatever trigger each
   matched, in `:order` (then event order, then declaration order)."
  [ix events]
  (->> (for [[ei ev] (map-indexed vector events)
             [ci c] (map-indexed vector (:consequences ix))
             :let [b (match-trigger (:when c) ev)]
             :when b]
         [[(or (:order c) 0) ei ci] (assoc c ::trigger-binding b)])
       (sort-by first)
       (map second)))

(declare run-events)

(defn- run-consequence [ix world c depth out]
  (let [bs (q/q (ctx ix world) (vec (:where c)) (::trigger-binding c))
        effects (into (moves->effects (:moves c)) (:then c))]
    (reduce (fn [[world out] b]
              (let [{w :world :keys [record events]} (step-record ix world (:name c) :consequence b effects nil)]
                (run-events ix w events (inc depth) (update out :trace conj (assoc record :depth depth)))))
            [world (update-in out [:fired (:name c)] (fnil #(-> % (update :triggered inc) (update :bindings + (count bs)))
                                                            {:triggered 0 :bindings 0}))]
            bs)))

(defn- run-events [ix world events depth out]
  (when (> depth 30) (throw (ex-info "consequences cascade deeper than 30" {:events events})))
  (reduce (fn [[w out] c] (run-consequence ix w c depth out)) [world out] (consequences-for ix events)))

(defn with-derived
  "`world` with every attribute derived by a query recomputed: `(q ?self ?v)`."
  [ix world]
  (reduce (fn [w {a :attr r :query}]
            (let [k (q/kind-of a)]
              (reduce (fn [w id]
                        (let [v (some #(get % '?v) (q/q (ctx ix w) [(list r '?self '?v)] {'?self id}))]
                          (if (nil? v) (update-in w [k id] dissoc a) (assoc-in w [k id a] v))))
                      w (keys (get w k)))))
          world (:derived ix)))

(defn execute
  "Execute `action` with `input` on `world`, assumed admitted: {:world the
   predicted world :trace [record ..] :problems [..] :fired {consequence
   {:triggered :bindings}} :case}."
  [ix world action input]
  (let [{:keys [binding variant] :as adm} (admission ix world action input)
        a (or variant (action-of ix action))
        effects (into (moves->effects (:moves a)) (:effects a))
        {w :world :keys [record events]}
        (step-record ix world action :action binding effects
                     {:event :completed :name action :input input :binding binding})
        record (cond-> (assoc record :depth 0) (:case adm) (assoc :case (:case adm)))
        [w out] (run-events ix w events 1 {:trace [record] :fired {}})]
    {:world (with-derived ix w)
     :trace (:trace out)
     :fired (:fired out)
     :case (:case adm)
     :problems (vec (mapcat :problems (:trace out)))}))

;; ── obligations ─────────────────────────────────────────────────────────────

(defn obligations-held
  "Every obligation `world` holds: one per binding of an obligation's
   `:whenever`, as {:obligation :actor :key :binding :alternatives [{:action
   :input :admitted?}]}. `:fill` (action input -> input) completes an
   alternative's input with what its obligation does not name, before
   admission is asked."
  ([ix world] (obligations-held ix world {}))
  ([ix world {:keys [fill]}]
   (let [c (ctx ix world)]
     (for [o (:obligations ix)
           b (q/q c (:whenever o) {})]
       {:obligation (:name o)
        :actor (:actor o)
        :key [(:name o) (into (sorted-map-by #(compare (str %1) (str %2))) b)]
        :binding b
        :alternatives (vec (for [[an terms] (:owes o)
                                 :let [input (q/subst b terms)]]
                             {:action an :input input
                              :admitted? (:admitted? (admission ix world an (if fill (fill an input) input)))}))}))))

(defn discharges?
  "Whether step `{:action :input}` is one of obligation `held`'s alternatives:
   the same action, its input agreeing with every input the alternative
   names; a collection named is discharged by any that holds it."
  [held {:keys [action input]}]
  (some (fn [alt] (and (= action (:action alt))
                       (every? (fn [[k v]] (let [x (get input k)]
                                             (if (and (coll? v) (coll? x)) (every? (set x) v) (= v x))))
                               (:input alt))))
        (:alternatives held)))

(defn owed
  "The steps owed in `world`: for each obligation held, `{:obligation :action
   :input}` for each of its alternatives that is admitted (after `:fill`)."
  ([ix world] (owed ix world {}))
  ([ix world {:keys [fill] :as opts}]
   (for [h (obligations-held ix world opts), alt (:alternatives h)
         :when (:admitted? alt)]
     {:obligation (:obligation h) :action (:action alt)
      :input (if fill (fill (:action alt) (:input alt)) (:input alt))})))

;; ── multiplicity: invariants it stands for ─────────────────────────────────

(defn multiplicity-problems
  "What is ill-formed in the multiplicities `attrs` declare: a lower bound
   other than 0 or 1, an upper other than 1 or :n (the conditions count no
   further), and a bound that says nothing (0..n, or 0..1 on a reference to
   one)."
  [attrs]
  (vec (for [[k a] (sort-by key attrs)
             [dir b] [[:card (:card a)] [:inverse (:inverse a)]]
             :when b
             :let [[lo hi] b]
             issue (cond-> []
                     (not (#{0 1} lo)) (conj :min-not-0-or-1)
                     (not (#{1 :n} hi)) (conj :max-not-1-or-n)
                     (= [0 :n] b) (conj :says-nothing)
                     (and (= :card dir) (= [0 1] b) (= :ref (:kind a))) (conj :says-nothing))]
         {:problem :multiplicity-ill-formed :attribute k :bound dir :issue issue})))

(defn multiplicity-invariants
  "The invariants the multiplicities of `attrs` stand for, named
   `<attr>.at-least-one`, `.at-most-one`, `.inverse-at-least-one` and
   `.inverse-at-most-one`. `:while` (clauses over `?self`, the holder)
   restricts which holders count. The system's own name for each is read from
   the attribute's `:verdict/system` property."
  [attrs]
  (vec
   (for [[attr {:keys [card inverse to kind properties] w :while}] (sort-by key attrs)
         :let [holder (q/kind-of attr)
               sys (:verdict/system properties)
               w (fn [v] (q/rename-self (vec w) v))
               nm (fn [s] (keyword (namespace attr) (str (name attr) "." s)))]
         [n clauses about]
         (concat
          (when card
            (cond-> []
              (= 1 (first card))
              (conj [:at-least-one (-> [['?self (keyword (name holder) "id") '_]] (into (w '?self))
                                       (conj (list 'not ['?self attr '_])))
                     holder])
              (and (= 1 (second card)) (= :refs kind))
              (conj [:at-most-one (into [['?self attr '?x] ['?self attr '?y] '[(not= ?x ?y)]] (w '?self)) holder])))
          (when inverse
            (cond-> []
              (= 1 (first inverse))
              (conj [:inverse-at-least-one [['?self (keyword (name to) "id") '_]
                                            (apply list 'not ['?h attr '?self] (w '?h))]
                     to])
              (= 1 (second inverse))
              (conj [:inverse-at-most-one (-> [['?h1 attr '?self]] (into (w '?h1))
                                              (conj ['?h2 attr '?self]) (into (w '?h2)) (conj '[(not= ?h1 ?h2)]))
                     to]))))]
     {:name (nm (name n)) :system (get sys n) :about about :multiplicity attr
      :doc (str (name attr) ": " (case n
                                   :at-least-one "holds one value or more"
                                   :at-most-one "holds at most one value"
                                   :inverse-at-least-one (str "every " (name to) " is held by one or more")
                                   :inverse-at-most-one (str "no " (name to) " is held by two")))
      :find '[?self] :where clauses})))

;; ── invariants and the world diff ──────────────────────────────────────────

(defn violations
  "Every violation of an invariant in `world`: {:invariant :system :tuple}."
  [ix world]
  (vec (for [inv (:invariants ix)
             t (q/query (ctx ix world) {:find (:find inv) :where (:where inv)})]
         {:invariant (:name inv) :system (:system inv) :tuple t})))

(defn- norm [v]
  (cond (nil? v) ::absent
        (map? v) v
        (coll? v) (if (empty? v) ::absent (set v))
        :else v))

(def ^:private validator
  (memoize (fn [registry shape] (mc/validator shape {:registry registry}))))

(defn- same-value?
  [ix attr p a]
  (let [opq (get-in ix [:compare :opaque])]
    (if (contains? opq attr)
      (let [pp (not= ::absent (norm p)) ap (not= ::absent (norm a))
            shape (get opq attr)
            ok? (fn [v] (or (nil? shape) (every? (validator (:registry ix) shape) (q/values-of v))))]
        (and (= pp ap) (or (not pp) (and (ok? p) (ok? a)))))
      (= (norm p) (norm a)))))

(defn- entity-diff [ix k id p a]
  (cond
    (and p (not a)) [[k id :exists true false]]
    (and a (not p)) [[k id :exists false true]]
    :else (for [attr (sort (distinct (concat (keys p) (keys a))))
                :when (and (not ((get-in ix [:compare :ignore]) attr))
                           (not (same-value? ix attr (get p attr) (get a attr))))]
            [k id attr (get p attr) (get a attr)])))

(defn- exact-diff [ix predicted actual]
  (vec (for [k (sort (get-in ix [:compare :kinds]))
             :let [pm (get predicted k {}) am (get actual k {})]
             id (sort-by pr-str (distinct (concat (keys pm) (keys am))))
             d (entity-diff ix k id (get pm id) (get am id))]
         d)))

(defn- created-ids [before w kinds]
  (into {} (for [k kinds
                 :let [ids (remove #(contains? (get before k) %) (keys (get w k)))]
                 :when (seq ids)]
             [k (vec (sort-by pr-str ids))])))

(defn- names-kind
  "The entity kind whose ids attribute `attr` holds: its own kind for an id,
   the target of a reference; nil for any other."
  [ix attr]
  (if (= "id" (name attr))
    (q/kind-of attr)
    (when (#{:ref :refs} (get-in ix [:attrs attr :kind])) (get-in ix [:attrs attr :to]))))

(defn- rename-entity
  "Entity `e` with every id it holds renamed by `sigma` ({kind {from to}}),
   typed by the vocabulary: an id is renamed only where an attribute names
   its kind, so ids that coincide across kinds stay apart."
  [ix sigma e]
  (into {} (for [[attr v] e]
             [attr (if-let [k (names-kind ix attr)]
                     (let [s (get sigma k {})]
                       (cond (set? v) (set (map #(get s % %) v))
                             (sequential? v) (mapv #(get s % %) v)
                             :else (get s v v)))
                     v)])))

(defn- rename-world [ix sigma actual]
  (if (every? empty? (vals sigma))
    actual
    (reduce (fn [w k]
              (let [sk (get sigma k {})]
                (assoc w k (into {} (for [[id e] (get actual k)] [(get sk id id) (rename-entity ix sigma e)])))))
            actual (filter #(contains? actual %) (get-in ix [:compare :kinds])))))

(defn- search-renaming
  [ix predicted actual cp ca pinned budget]
  (let [slots (vec (for [[k ids] (sort-by key ca), id ids] [k id]))
        nodes (atom 0)]
    (when (every? (fn [k] (= (count (get cp k)) (count (get ca k)))) (distinct (concat (keys cp) (keys ca))))
      (letfn [(walk-slots [i sigma used]
                (when (< (swap! nodes inc) budget)
                  (if (= i (count slots))
                    (when (empty? (exact-diff ix predicted (rename-world ix sigma actual))) sigma)
                    (let [[k aid] (nth slots i)
                          pin (get pinned k #{})
                          cands (cond->> (remove (get used k #{}) (get cp k))
                                  (pin aid) (filter #{aid})
                                  true (remove #(and (pin %) (not= % aid)))
                                  true (sort-by #(if (= % aid) 0 1)))]
                      (some (fn [pid]
                              (walk-slots (inc i) (assoc-in sigma [k aid] pid) (update used k (fnil conj #{}) pid)))
                            cands)))))]
        (walk-slots 0 {} {})))))

(defn- best-effort-renaming
  [ix predicted actual cp ca pinned]
  (reduce
   (fn [sigma [k aid]]
     (let [used (set (vals (get sigma k)))
           ae (get-in actual [k aid])
           score (fn [pid] (let [pe (get-in predicted [k pid])]
                             (count (for [[attr v] ae
                                          :when (and (not= attr (keyword (name k) "id")) (same-value? ix attr (get pe attr) v))]
                                      attr))))
           best (->> (get cp k)
                     (remove used) (remove (get pinned k #{})) (remove (set (get ca k)))
                     (map (juxt identity score))
                     (sort-by (juxt (comp - second) (comp pr-str first))) ffirst)]
       (if best (assoc-in sigma [k aid] best) sigma)))
   {}
   (for [[k ids] (sort-by key ca), id ids :when (not (contains? (set (get cp k)) id))] [k id])))

(defn world-diff
  "Attribute-level differences between `predicted` and `actual` over the
   compared kinds: `[kind id attr predicted actual]`, or `[kind id :exists p
   a]` for an entity on one side only. nil and empty are absent, collections
   compare as sets, an opaque attribute for presence and shape only.

   Given `{:before world}`, the comparison is up to a renaming of the entities
   the step created: the system's new ids are matched to the model's by
   content, and the diff is empty when some bijection per kind makes the
   worlds agree. `:pinned` ({kind #{id}}) are ids the step's input supplied,
   which must be the system's too. With no bijection, the diff is read under a
   best-effort pairing. The renaming used is the result's metadata
   `:renaming`."
  ([ix predicted actual] (exact-diff ix predicted actual))
  ([ix predicted actual {:keys [before pinned budget] :or {budget 4000}}]
   (let [d (exact-diff ix predicted actual)]
     (if (or (empty? d) (nil? before))
       d
       (let [kinds (get-in ix [:compare :kinds])
             cp (created-ids before predicted kinds)
             ca (created-ids before actual kinds)]
         (if (and (empty? cp) (empty? ca))
           d
           (if-let [sigma (search-renaming ix predicted actual cp ca pinned budget)]
             (with-meta [] {:renaming sigma})
             (let [sigma (best-effort-renaming ix predicted actual cp ca pinned)]
               (with-meta (exact-diff ix predicted (rename-world ix sigma actual)) {:renaming sigma})))))))))

;; ── static reading ──────────────────────────────────────────────────────────

(defn variants
  "Action `a` as the variants it may take: itself, or one per named outcome."
  [a]
  (if-let [cs (seq (:cases a))] (mapv #(variant a %) cs) [a]))

(defn- effect-clauses [effects]
  (for [e (tree-seq coll? seq effects)
        :when (and (vector? e) (#{:for-each :when} (first e)) (vector? (second e)))]
    (second e)))

(defn clause-sets
  "Every condition in the declarations, with where it stands."
  [ix]
  (let [d (:domain ix)]
    (concat
     (for [a (vals (:actions ix))] [[:action (:name a) :where] (vec (:where a))])
     (for [a (vals (:actions ix)), c (:cases a)] [[:action (:name a) (:case c)] (vec (:where c))])
     (for [a (vals (:actions ix)), v (variants a), cs (effect-clauses (:effects v))] [[:action (:name a) :effects] cs])
     (for [r (vals (:requirements ix)) :when (:holds r)] [[:requirement (:name r)] (:holds r)])
     (for [qd (:queries d), c (or (seq (:cases qd)) [qd])] [[:query (:name qd)] (vec (:where c))])
     (for [i (:invariants d)] [[:invariant (:name i)] (:violation i)])
     (for [c (:consequences ix)] [[:consequence (:name c) :where] (vec (:where c))])
     (for [c (:consequences ix), cs (effect-clauses (:then c))] [[:consequence (:name c) :then] cs])
     (for [o (:obligations ix)] [[:obligation (:name o)] (:whenever o)])
     (for [[an p] (:promises ix)] [[:promise an] (:holds p)])
     (for [s (:scenarios d), [i cs] (map-indexed vector (:then s))] [[:scenario (:name s) i] cs])
     (for [[k a] (:attrs ix) :when (:while a)] [[:multiplicity k] (:while a)]))))

(defn moves-of
  "Every move a declaration makes: [who attribute from to]."
  [ix]
  (let [from-effects (fn [who effects]
                       (for [e (tree-seq coll? seq effects)
                             :when (and (vector? e) (= :move (first e)))
                             :let [[_ _ a mv] e]
                             [f t] (move-pairs mv), f (if (set? f) f #{f})]
                         [who a f t]))
        from-moves (fn [who moves] (for [[_ am] moves, [a mv] am, [f t] (move-pairs mv), f (if (set? f) f #{f})] [who a f t]))]
    (concat
     (for [a (vals (:actions ix)), v (variants a), m (concat (from-moves (:name a) (:moves v)) (from-effects (:name a) (:effects v)))] m)
     (for [c (:consequences ix), m (concat (from-moves (:name c) (:moves c)) (from-effects (:name c) (:then c)))] m))))

(defn edge-report
  "Each lifecycle edge, `{:attribute :from :to :taken-by [who ..]}`, `:self?`
   on an edge from a state to itself. A move whose `to` is a variable can take
   any edge from its `from`."
  [ix]
  (let [mv (moves-of ix)]
    (vec (for [[a lc] (sort-by key (:lifecycles ix))
               [f ts] (sort-by (comp pr-str key) (:edges lc))
               t (sort-by pr-str ts)]
           (cond-> {:attribute a :from f :to t
                    :taken-by (vec (distinct (for [[who ma mf mt] mv
                                                   :when (and (= ma a) (or (q/lvar? mf) (= mf f)) (or (q/lvar? mt) (= mt t)))]
                                               who)))}
             (= f t) (assoc :self? true))))))

(defn- arity-problems
  "Calls to a query with the wrong number of arguments."
  [ix where clauses]
  (for [c (q/clause-seq clauses)
        :when (and (seq? c) (not ('#{not not-join or or-join and} (first c))))
        :let [qd (get-in ix [:queries (first c)])]
        :when (and qd (not= (count (rest c)) (count (:params qd))))]
    {:problem :query-arity :at where :query (first c) :takes (count (:params qd)) :given (count (rest c))}))

(defn problems
  "What the declarations get wrong, read without running anything: words a
   condition names that do not exist, and the domain laws.

     :unknown-attribute      a condition reads an attribute the vocabulary lacks
     :undefined-rule / :recursive-rule / :query-arity   a query called that is not declared,
                             calls itself, or is given the wrong number of arguments
     :group-member-param     a requirement group member takes a parameter the group does not
     :edge-unenacted         a lifecycle edge no action or consequence takes
     :state-without-exit     a state that is not terminal and has no edge out
     :requirement-unused     a requirement no action, case or used group requires
     :obligation-undischargeable  an obligation none of whose actions its actor may take
     :multiplicity-ill-formed     see `multiplicity-problems`
     :trigger-state-never-entered  a consequence waits for a state no edge enters
     :passes-without-a-clock       a `[:passes ..]` trigger with no clock
     :clock-without-time     a domain with a clock indexed with no `:time`, so
                             time could never pass
     :consequences-unordered       consequences on one trigger with no order between them"
  [ix]
  (let [sets (clause-sets ix)
        known (set (keys (:attrs ix)))
        calls (fn [xs] (for [x xs, [nm] (:requires x)] nm))
        required (set (calls (mapcat variants (vals (:actions ix)))))
        used (loop [used required]
               (let [more (into used (mapcat #(get-in ix [:requirements % :all]) used))]
                 (if (= more used) used (recur more))))
        entered (fn [a] (into (set (mapcat val (get-in ix [:lifecycles a :edges]))) (get-in ix [:lifecycles a :initial])))]
    (vec
     (concat
      (q/rule-problems (:rules ix) (map second sets))
      (for [[where cs] sets, p (arity-problems ix where cs)] p)
      (distinct (for [[where cs] sets, a (q/attributes cs {}) :when (not (known a))]
                  {:problem :unknown-attribute :at where :attribute a}))
      (for [r (vals (:requirements ix)) :when (:all r)
            m (:all r), p (:params (get-in ix [:requirements m]))
            :when (not (some #{p} (:params r)))]
        {:problem :group-member-param :requirement (:name r) :member m :param p})
      (for [e (edge-report ix) :when (empty? (:taken-by e))]
        {:problem :edge-unenacted :attribute (:attribute e) :from (:from e) :to (:to e)})
      (for [[a lc] (sort-by key (:lifecycles ix))
            st (sort-by pr-str (distinct (concat (:initial lc) (keys (:edges lc)) (mapcat val (:edges lc)))))
            :when (and (not (contains? (:terminal lc) st)) (empty? (get-in lc [:edges st])))]
        {:problem :state-without-exit :attribute a :state st})
      (for [nm (sort-by str (keys (:requirements ix))) :when (not (used nm))]
        {:problem :requirement-unused :requirement nm})
      (for [o (:obligations ix)
            :let [mays (for [[an] (:owes o) :let [by (:by (get-in ix [:actions an]))]] (if (set? by) by #{by}))]
            :when (not (some #(contains? % (:actor o)) mays))]
        {:problem :obligation-undischargeable :obligation (:name o) :actor (:actor o)})
      (multiplicity-problems (:attrs ix))
      (for [c (:consequences ix) :let [[k _ a st] (:when c)]
            p (case k
                :becomes (for [s (if (set? st) st #{st}) :when (not (contains? (entered a) s))]
                           {:problem :trigger-state-never-entered :consequence (:name c) :attribute a :state s})
                :passes (when-not (:time ix) [{:problem :passes-without-a-clock :consequence (:name c)}])
                nil)]
        p)
      (when (and (get-in ix [:domain :clock]) (not (:time ix)))
        [{:problem :clock-without-time :clock (get-in ix [:domain :clock])}])
      (for [[t cs] (group-by :when (:consequences ix))
            :when (and (> (count cs) 1) (not= (count cs) (count (distinct (map :order cs)))))]
        {:problem :consequences-unordered :trigger t :consequences (mapv :name cs)})))))

(defn weight-problems
  "What is wrong with a run's `weights`, `{action positive-int}`."
  [ix weights]
  (vec (concat
        (for [[a _] weights :when (not (get-in ix [:actions a]))] {:problem :weight-of-no-action :action a})
        (for [[a w] weights :when (not (pos-int? w))] {:problem :weight-not-positive :action a :weight w}))))
