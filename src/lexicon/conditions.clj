(ns lexicon.conditions
  "Conditions over a vocabulary's entities and value shapes: one language,
   its normal form (the one shape `normalize` rewrites every condition
   into), its partial evaluation and its meaning.

     true | false
     [:and c ..] [:or c ..] [:not c]
     [:= k x]     attribute `k` is `x`
     [:< k x]     attribute `k` is before `x`; also `:<=`, `:>`, `:>=`
     [:in k xs]   attribute `k` is one of `xs`
     [:some k c]  some entity reference or relation `k` reaches meets `c`

   `x` is a literal of `k`'s schema or `[:param p]`, a value bound later.
   The meaning is two-valued, whatever evaluates it: a literal nil is a
   value, so `[:= k nil]` holds where `k` is nil; a parameter bound to nil
   equals nothing, so `[:= k [:param p]]` never holds for it and its
   `[:not ..]` always does. Nothing is before or after nil: an ordering
   comparison holds only where both sides are values, so `[:not [:< k x]]`
   holds where `k` is nil.

   An `:in` may take its values from a parameter, `[:in k [:param p]]`: a
   collection bound later, of which nil is never a member, so it holds
   where `k` is one of its non-nil values and for no nil `k`.

   A condition may also test a parameter itself, `[:= [:param p] x]` or
   `[:in [:param p] xs]`: what a rule says about whoever it is evaluated
   for. `fold` evaluates those once the parameters are known, before
   `normalize`, which refuses one left standing. A parameter folded changes
   the condition's shape; one bound changes only a value, so a store
   compiles a condition once for every value of what is bound.

   `holds?` is the reference meaning, over a value read in memory. A store
   evaluating conditions itself, in SQL say, is held to it."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]))

(defn- fail
  [msg data]
  (throw (ex-info msg data)))

(defn param?
  "Whether `x` is `[:param p]`."
  [x]
  (and (vector? x) (= :param (first x)) (= 2 (count x))))

(defn- target-of
  "The entity a reference or relation `k` reaches."
  [vocab k]
  (let [a (lexicon/attribute-of vocab k)]
    (case (:kind a)
      :reference (:to a)
      :relation (keyword (namespace (:join a)))
      nil)))

(defn- junction
  [op unit xs]
  (cond
    (some #(= (not unit) %) xs) (not unit)
    :else (let [xs (->> xs
                        (mapcat #(if (and (vector? %) (= op (first %))) (rest %) [%]))
                        (remove #(= unit %))
                        distinct
                        (sort-by pr-str))]
            (case (count xs) 0 unit 1 (first xs) (into [op] xs)))))

(defn fold
  "Condition `c` with every parameter `values` binds evaluated where it
   decides on its own: a test of the parameter becomes true or false, a
   parameter's collection becomes an `:in`'s values (nil never among them,
   as when it is bound), and an attribute compared to a parameter bound to
   nil becomes false (it equals nothing). Every other parameter stays, for
   a store to bind, and so does a test of one parameter against another
   that is not given. Constants are left
   for `normalize` to fold."
  [c values]
  (letfn [(known? [x] (and (param? x) (contains? values (second x))))
          (value [x] (get values (second x)))
          (walk [c]
            (if (boolean? c)
              c
              (let [[op & args] c]
                (case op
                  (:and :or) (into [op] (map walk args))
                  :not [:not (walk (first args))]
                  :some [:some (first args) (walk (second args))]
                  :=
                  (let [[k x] args]
                    (cond
                      (and (known? k) (param? x) (not (known? x))) c
                      (known? k) (let [v (value k)] (and (some? v) (= v (if (known? x) (value x) x))))
                      (param? k) c
                      (known? x) (let [v (value x)] (if (nil? v) false [:= k v]))
                      :else c))
                  (:< :<= :> :>=)
                  (let [[k x] args]
                    (if (known? x)
                      (let [v (value x)] (if (nil? v) false [op k v]))
                      c))
                  :in
                  (let [[k xs] args]
                    (cond
                      (and (known? k) (param? xs) (not (known? xs))) c
                      (known? k) (let [v (value k)] (and (some? v) (contains? (set (if (known? xs) (value xs) xs)) v)))
                      (param? k) c
                      (known? xs) [:in k (set (remove nil? (value xs)))]
                      :else c))
                  (fail (str "not a condition: " (pr-str c)) {:condition c})))))]
    (walk c)))

(def ^:private orderings
  "The ordering comparisons, as the test of what `compare` gives."
  {:< neg? :<= (complement pos?) :> pos? :>= (complement neg?)})

(defn- checker
  "A function refusing what is no value of attribute `k`, schema `s`. Nil
   and a parameter pass: nil is compared as the absence of a value, and a
   parameter is bound later."
  [k s]
  (let [valid? (m/validator s)]
    (fn [x]
      (when-not (or (nil? x) (param? x) (valid? x))
        (fail (str (pr-str x) " is no value of " k) {:key k :value x})))))

(defn normalize
  "Condition `c` over entity `e` rewritten into the one form `holds?`,
   `reads`, `arms` and a store read, and which they never re-derive:

   - every compared attribute is `e`'s own, or of the entity the `:some`
     around it crosses to; an attribute of an entity `e`'s one reference to
     it reaches (see `lexicon/reach`) is wrapped in `[:some reference ..]`;
   - constants are folded: an `:and` with a false member is false, an `:in`
     of no values is false, nested junctions flatten, and a crossing of a
     reference that is never nil to any instance at all is true (a
     reference names an instance that exists);
   - the members of a junction are in one order, so two conditions that
     say the same members compare equal;
   - nil is compared only by `[:= k nil]`: an `:in` holding nil becomes
     that, alone or as an arm of an `:or`, and an ordering against a
     literal nil is false, so nil reads as a value from the condition
     alone.

   Throws for what `vocab` does not allow: an attribute `e` does not reach,
   a relation compared, a parameter tested (`fold` evaluates those first),
   or a literal its attribute's schema refuses."
  [vocab e c]
  (if (boolean? c)
    c
    (let [[op & args] c]
      (case op
        :and (junction :and true (map #(normalize vocab e %) args))
        :or (junction :or false (map #(normalize vocab e %) args))
        :not (let [x (normalize vocab e (first args))] (if (boolean? x) (not x) [:not x]))
        (:= :in :< :<= :> :>=)
        (let [[k x] args
              _ (when (param? k)
                  (fail (str "the parameter " (second k) " is tested; fold it first") {:condition c}))
              a (or (lexicon/attribute-of vocab k) (fail (str "no attribute " k) {:entity e :key k}))]
          (when (= :relation (:kind a))
            (fail (str k " is a relation; it is crossed with :some") {:key k}))
          (cond
            (not= (namespace k) (name e)) (normalize vocab e [:some (:key (lexicon/reach vocab e k)) c])
            (= op :=) (do ((checker k (:schema a)) x) c)
            (orderings op) (do ((checker k (:schema a)) x) (if (nil? x) false c))
            (param? x) c
            :else (let [xs (set x)]
                    (run! (checker k (:schema a)) xs)
                    (junction :or false
                              [(if (empty? (disj xs nil)) false [:in k (disj xs nil)])
                               (if (contains? xs nil) [:= k nil] false)]))))
        :some
        (let [[k inner] args
              t (target-of vocab k)]
          (when-not (and t (= (namespace k) (name e)))
            (fail (str k " is no reference or relation of " e) {:entity e :key k}))
          (let [x (normalize vocab t inner)
                a (lexicon/attribute-of vocab k)]
            (cond
              (false? x) false
              (and (true? x) (= :reference (:kind a)) (not (:nullable? a))) true
              :else [:some k x])))
        (fail (str "not a condition: " (pr-str c)) {:entity e :condition c})))))

(defn lift
  "Condition `c` over the entity at the end of references `hops`, as a
   condition over the entity they start from."
  [hops c]
  (if (boolean? c) c (reduce (fn [c k] [:some k c]) c (reverse hops))))

(defn arms
  "The members of a top-level `:or` of normalized condition `c`, else `[c]`: a
   store can read each on its own and union the rows."
  [c]
  (if (and (vector? c) (= :or (first c))) (vec (rest c)) [c]))

(defn reads
  "The selection, over entity `e`, of what `holds?` needs in a value to
   decide normalized condition `c`: the attributes it compares, a reference or
   relation it crosses nested with what the condition over it reads, each
   entity's id too. `e` may be a value shape, which has no id to read."
  [vocab e c]
  (letfn [(sel [e c]
            (if (boolean? c)
              {}
              (let [[op & args] c]
                (case op
                  (:and :or :not) (apply merge-with merge {} (map #(sel e %) args))
                  (:= :in :< :<= :> :>=) {(first args) nil}
                  :some (let [[k inner] args
                              t (target-of vocab k)]
                          {k (merge-with merge {(:id (lexicon/entity-named vocab t)) nil} (sel t inner))})))))
          (selection [m]
            (mapv (fn [[k sub]] (if (nil? sub) k {k (selection sub)})) m))]
    (selection (merge (when-let [id (:id (lexicon/shape-named vocab e))] {id nil})
                      (sel e c)))))

(defn- bound
  [params x]
  (if (param? x)
    (let [p (second x)]
      (when-not (contains? params p)
        (fail (str "no value bound to parameter " p) {:param p}))
      (get params p))
    x))

(defn- held
  "What `value` holds for attribute `k`. A reference the condition also
   crosses is read nested (`reads`), and is then the id of what it
   reaches."
  [vocab value k]
  (let [v (get value k)]
    (if (map? v)
      (get v (:id (lexicon/entity-named vocab (target-of vocab k))))
      v)))

(defn holds?
  "Whether normalized condition `c` over entity `e` holds for `value`, a value
   holding what `(reads vocab e c)` selects, with `params` binding every
   `[:param p]`: the meaning of `c`."
  [vocab e c value params]
  (if (boolean? c)
    c
    (let [[op & args] c]
      (case op
        :and (every? #(holds? vocab e % value params) args)
        :or (boolean (some #(holds? vocab e % value params) args))
        :not (not (holds? vocab e (first args) value params))
        := (let [[k x] args
                 v (bound params x)]
             (and (not (and (param? x) (nil? v))) (= (held vocab value k) v)))
        (:< :<= :> :>=) (let [[k x] args
                              v (bound params x)
                              mine (held vocab value k)]
                          (boolean (and (some? v) (some? mine) ((orderings op) (compare mine v)))))
        :in (let [[k xs] args
                  v (held vocab value k)]
              (if (param? xs)
                (boolean (and (some? v) (some #(= v %) (bound params xs))))
                (contains? xs v)))
        :some (let [[k inner] args
                    t (target-of vocab k)
                    x (get value k)]
                (if (= :reference (:kind (lexicon/attribute-of vocab k)))
                  (boolean (and x (holds? vocab t inner x params)))
                  (boolean (some #(holds? vocab t inner % params) x))))))))
