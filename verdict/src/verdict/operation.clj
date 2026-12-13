(ns verdict.operation
  "Operations and invariants, declared as data over a Lexicon vocabulary, and
   checked against it.

   An OPERATION is something an actor may enact upon the domain:

     {:operation/name     :order/place          ; qualified keyword
      :operation/by       :customer             ; who enacts it
      :operation/input    :place-order          ; a value shape of the vocabulary
      :operation/on       :place-order/order    ; the input reference it acts upon
      :operation/requires [..]                  ; when the system admits it
      :operation/assumes  [..]                  ; what its actor promises, unchecked by the system
      :operation/ensures  [..]                  ; what holds after it
      :operation/enacts   {..}}                 ; the system's command: the adapter reads it

   Its input is a value shape: each reference in it names an entity the
   operation reads or acts upon, and a reference marked `{:verdict/mint true}`
   names one it creates. `requires`, `assumes` and `ensures` are conditions
   (`verdict.condition`) over the input, where `[:param p]` is the input's key
   `p`; `ensures` is read in the world after, with `[:before k]` and
   `:each-before` reading the world before. A condition left out is true.

   `requires` is what the system decides: the system admits the operation
   exactly when it holds. `assumes` is what the actor promises and the system
   never checks (a report of an outside fact is only ever sent when it is
   true); a generator honours it, and nothing holds the system to refuse what
   breaks it.

   An INVARIANT holds of every entity of one kind, in every world the system
   reaches:

     {:invariant/name :order/placed-has-lines
      :invariant/on   :order
      :invariant/holds [..]
      :invariant/system :placed-without-lines}  ; optional: the system's own name for it

   Both are literal data, readable from source. Any other key is the caller's."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]
   [verdict.condition :as c]))

(defn by-name
  "Operations `ops` by their name."
  [ops]
  (into {} (map (juxt :operation/name identity)) ops))

(defn entries
  "The keys of operation `op`'s input as `{:key :props :schema :attribute}`, in
   declared order."
  [vocab op]
  (let [{:keys [schema attrs]} (lexicon/shape-named vocab (:operation/input op))]
    (vec (for [[k p s] (m/children schema)]
           {:key k :props (or p {}) :schema s :attribute (attrs k)}))))

(defn mint?
  "Whether input entry `e` names an entity its operation creates."
  [e]
  (true? (get-in e [:props :verdict/mint])))

(def ^:private conditions [:operation/requires :operation/assumes :operation/ensures])

(defn- operation-problems
  [vocab op]
  (let [n (:operation/name op)
        tag #(assoc % :operation n)
        input (:operation/input op)
        shape (try (lexicon/shape-named vocab input) (catch Exception _ nil))]
    (map tag
         (concat
          (when-not (qualified-keyword? n) [{:problem :name-not-qualified}])
          (when-not (keyword? (:operation/by op)) [{:problem :no-actor}])
          (when-not (contains? op :operation/enacts) [{:problem :enacts-nothing}])
          (cond
            (nil? shape) [{:problem :no-input-shape :input input}]
            (:id shape) [{:problem :input-is-an-entity :input input}]
            :else
            (let [es (entries vocab op)
                  keys (set (map :key es))
                  on (:operation/on op)]
              (concat
               (when-not (= :reference (get-in (some #(when (= on (:key %)) %) es) [:attribute :kind]))
                 [{:problem :on-is-no-input-reference :on on}])
               (for [e es
                     :when (and (mint? e) (not= :reference (get-in e [:attribute :kind])))]
                 {:problem :mint-on-no-reference :key (:key e)})
               (for [k conditions
                     :let [cnd (get op k true)]
                     p (c/problems vocab input cnd keys)]
                 (assoc p :in k)))))))))

(defn- invariant-problems
  [vocab inv]
  (let [n (:invariant/name inv)
        on (:invariant/on inv)
        shape (try (lexicon/shape-named vocab on) (catch Exception _ nil))]
    (map #(assoc % :invariant n)
         (concat
          (when-not (qualified-keyword? n) [{:problem :name-not-qualified}])
          (cond
            (nil? shape) [{:problem :no-entity :on on}]
            (nil? (:id shape)) [{:problem :invariant-on-a-value-shape :on on}]
            :else (c/problems vocab on (:invariant/holds inv true) #{}))))))

(defn problems
  "What is wrong with operations `ops` and invariants `invs` over `vocab`, as
   data; empty when every declaration is well-formed. A name given twice is a
   problem, as is anything `verdict.condition/problems` finds in a condition,
   an input that is no value shape, an `:operation/on` that is no reference of
   the input, and a mint mark on a key that is no reference."
  [vocab ops invs]
  (vec (concat
        (for [[n k] (frequencies (map :operation/name ops)) :when (> k 1)]
          {:problem :operation-named-twice :operation n})
        (for [[n k] (frequencies (map :invariant/name invs)) :when (> k 1)]
          {:problem :invariant-named-twice :invariant n})
        (mapcat #(operation-problems vocab %) ops)
        (mapcat #(invariant-problems vocab %) invs))))

(defn weight-problems
  "What is wrong with `weights`, `{operation-name n}`, for operations `ops`,
   as data: a name no operation has, or a weight that is no positive integer."
  [ops weights]
  (let [names (set (map :operation/name ops))]
    (vec (concat
          (when-not (or (nil? weights) (map? weights))
            [{:problem :weights-not-a-map :weights weights}])
          (when (map? weights)
            (for [[n w] (sort-by (comp pr-str key) weights)
                  p [(when-not (contains? names n) {:problem :weight-of-no-operation :operation n})
                     (when-not (pos-int? w) {:problem :weight-not-positive :operation n :weight w})]
                  :when p]
              p))))))

(defn check!
  "Operations `ops` and invariants `invs`, or throws naming their problems."
  [vocab ops invs]
  (let [ps (problems vocab ops invs)]
    (when (seq ps)
      (throw (ex-info (str (count ps) " problem(s) in the declarations") {:problems ps})))
    {:operations ops :invariants invs}))
