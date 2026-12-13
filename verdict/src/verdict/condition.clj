(ns verdict.condition
  "The meaning of a condition over a vocabulary's entities and value shapes,
   read in memory. Lexicon carries a condition and never reads it; this is
   where one is checked and evaluated.

     true | false
     [:and c ..] [:or c ..] [:not c]
     [:= k x]          attribute `k` is `x`
     [:< k x]          `k` is before `x`; also `:<=`, `:>`, `:>=`
     [:in k xs]        `k` is one of `xs`
     [:some k c]       something `k` reaches meets `c`
     [:at-most n k c]  at most `n` of what `k` reaches meet `c`
     [:each-before k c] everything `k` reached in the world BEFORE meets `c` now

   `k` reaches through a reference (the entity it names), a relation (the
   entities whose reference names this one) or an attribute embedding a value
   shape (the value, or each of a collection of them).

   An operand `x` is a literal of `k`'s schema, or one of:

     [:param p]        a value bound by the caller: an operation's input key
     [:path k1 .. kn]  an attribute read through reaching keys from here
     [:before k]       this entity's `k` in the world before
     [:+ x y]          the sum of two operands

   The left of `:=` and `:in` may also be an operand, so `[:= [:param p] x]`
   tests what is bound.

   The meaning is two-valued and keeps the rule of Lexicon's removed language:
   a literal nil is a value, so `[:= k nil]` holds where `k` is nil; an
   operand that computes nil (a parameter bound to nil, a path that reaches
   nothing, a `:before` of nothing) equals nothing, so `[:= k [:param p]]`
   never holds for it. Nothing is before or after nil.

   A WORLD is every entity a vocabulary declares, by name and id:
   `{:order {1 {:order/id 1 ..}} :line {..}}`. A value shape has no place in
   it of its own: it is held where it is embedded, or is the focus a caller
   starts from (an operation's input)."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]))

(defn param?
  "Whether `x` is `[:param p]`."
  [x]
  (and (vector? x) (= :param (first x)) (= 2 (count x))))

(defn- form? [op x] (and (vector? x) (= op (first x))))

(defn operand?
  "Whether `x` is a computed operand rather than a literal."
  [x]
  (or (param? x) (form? :path x) (form? :before x) (form? :+ x)))

(def ^:private orderings
  {:< neg? :<= (complement pos?) :> pos? :>= (complement neg?)})

(def comparisons #{:= :< :<= :> :>= :in})

;; ── a world's index ─────────────────────────────────────────────────────────

(defn indexed
  "World `w`, carrying an index that the readings below fill lazily: a
   relation's members grouped by the id they refer back to, an entity's ids
   and members in one order. A world is read many times and never changed, so
   each is computed once per world instead of on every reading. A world
   without one (a plain map) reads the same, by scanning."
  [w]
  (if (::index (meta w)) w (vary-meta w assoc ::index (atom {}))))

(defn cached
  "What `(f)` answers for world `w` under `k`, computed once when `w` is
   `indexed`, and every time otherwise."
  [w k f]
  (if-let [idx (::index (meta w))]
    (let [hit (get @idx k ::none)]
      (if (= ::none hit)
        (let [v (f)] (swap! idx assoc k v) v)
        hit))
    (f)))

(defn members
  "The entities of `e` in world `w` as `[[id value] ..]`, in one order."
  [w e]
  (cached w [:members e] #(vec (sort-by (comp pr-str key) (get w e)))))

(defn ids
  "The ids of entity `e` in world `w`, in one order."
  [w e]
  (cached w [:ids e] #(vec (sort-by pr-str (keys (get w e))))))

;; ── reading the vocabulary ──────────────────────────────────────────────────

(defn- single?
  "Whether attribute schema `s` holds one value rather than a collection of
   them."
  [s]
  (let [s (m/schema s)
        s (if (= :maybe (m/type s)) (first (m/children s)) s)]
    (not (contains? #{:vector :sequential :set :+ :* :repeat} (m/type s)))))

(defn- crossing
  "How `k`, an attribute of shape `focus`, is crossed: `{:to shape :via kind}`
   with `:via` one of `:reference`, `:relation`, `:embedding`; nil when `k`
   reaches nothing."
  [vocab focus k]
  (let [a (lexicon/attribute-of vocab k)]
    (when (and a (= (namespace k) (name focus)))
      (case (:kind a)
        :reference {:to (:to a) :via :reference}
        :relation {:to (keyword (namespace (:join a))) :via :relation :join (:join a)}
        :value (when-let [[n] (seq (:embeds a))]
                 {:to n :via :embedding :one? (single? (:schema a))})
        nil))))

(defn- id-key [vocab shape] (:id (lexicon/shape-named vocab shape)))

(defn- reached
  "What `k` reaches from `value`, of shape `focus`, in `world`: `[[shape v] ..]`."
  [vocab world focus value k]
  (let [{:keys [to via join]} (crossing vocab focus k)]
    (case via
      :reference (when-some [id (get value k)]
                   (when-let [e (get-in world [to id])] [[to e]]))
      :relation (let [me (get value (id-key vocab focus))]
                  (when (some? me)
                    (get (cached world [:relation to join]
                                 #(group-by (fn [[_ e]] (get e join))
                                            (for [[_ e] (sort-by key (get world to))] [to e])))
                         me)))
      :embedding (let [v (get value k)]
                   (cond (map? v) [[to v]]
                         (sequential? v) (map (fn [x] [to x]) v)
                         :else nil))
      (throw (ex-info (str k " is no reference, relation or embedding of " focus)
                      {:focus focus :key k})))))

;; ── meaning ─────────────────────────────────────────────────────────────────

(declare operand)

(defn- was
  "What `value`, of shape `focus`, was in the world before: an entity by its
   id; a value shape by where it is embedded, as `holds?` carried it down in
   `:was`; nil where it was nothing, or where nothing says which it was."
  [{:keys [vocab before] :as ctx} focus value]
  (if-let [id (id-key vocab focus)]
    (get-in before [focus (get value id)])
    (:was ctx)))

(defn- inner-ctx
  "`ctx` for what `k` reaches from `value`, of shape `focus`: a single
   embedded value carries along what it was before, read through the same
   key; anything else is read before by its own id, or not at all."
  [ctx focus value k]
  (let [{:keys [via one?]} (crossing (:vocab ctx) focus k)]
    (if (and (= via :embedding) one?)
      (assoc ctx :was (let [w (was ctx focus value)] (when (map? w) (get w k))))
      (dissoc ctx :was))))

(defn- path-value
  [{:keys [vocab world]} focus value ks]
  (loop [f focus v value [k & more] ks]
    (cond (nil? v) nil
          (empty? more) (get v k)
          :else (let [[[f2 v2]] (reached vocab world f v k)] (recur f2 v2 more)))))

(defn operand
  "The value operand `x` stands for, at `value` of shape `focus`."
  [{:keys [vocab params before] :as ctx} focus value x]
  (cond
    (param? x) (get params (second x))
    (form? :path x) (path-value ctx focus value (rest x))
    (form? :before x) (get (was ctx focus value) (second x))
    (form? :+ x) (let [[_ a b] x
                       a (operand ctx focus value a)
                       b (operand ctx focus value b)]
                   (when (and (number? a) (number? b)) (+ a b)))
    :else x))

(defn- side
  "The left of a comparison: an attribute of `value`, or an operand."
  [ctx focus value k]
  (if (keyword? k) (get value k) (operand ctx focus value k)))

(defn holds?
  "Whether condition `c` holds of `value`, of entity or value shape `focus`.
   `ctx` is `{:vocab :world :before :params}`: the vocabulary, the world now,
   the world before (for `:before` and `:each-before`), and what each
   `[:param p]` is bound to."
  [{:keys [vocab world before] :as ctx} focus value c]
  (if (boolean? c)
    c
    (let [[op & args] c]
      (case op
        :and (every? #(holds? ctx focus value %) args)
        :or (boolean (some #(holds? ctx focus value %) args))
        :not (not (holds? ctx focus value (first args)))
        := (let [[k x] args
                 v (operand ctx focus value x)]
             (and (not (and (operand? x) (nil? v)))
                  (= (side ctx focus value k) v)))
        (:< :<= :> :>=) (let [[k x] args
                              v (operand ctx focus value x)
                              mine (side ctx focus value k)]
                          (boolean (and (some? v) (some? mine)
                                        ((orderings op) (compare mine v)))))
        :in (let [[k xs] args
                  v (side ctx focus value k)
                  xs (operand ctx focus value xs)]
              (boolean (and (some? v) (some #(= v %) xs))))
        :some (let [[k inner] args
                    ictx (inner-ctx ctx focus value k)]
                (boolean (some (fn [[f e]] (holds? ictx f e inner))
                               (reached vocab world focus value k))))
        :at-most (let [[n k inner] args
                       ictx (inner-ctx ctx focus value k)]
                   (<= (count (filter (fn [[f e]] (holds? ictx f e inner))
                                      (reached vocab world focus value k)))
                       n))
        :each-before (let [[k inner] args
                           then (was ctx focus value)
                           ictx (dissoc ctx :was)]
                       (every? (fn [[f e]]
                                 (let [fid (id-key vocab f)
                                       now (if fid (get-in world [f (get e fid)]) e)]
                                   (holds? ictx f now inner)))
                               (when then (reached vocab before focus then k))))
        (throw (ex-info (str "not a condition: " (pr-str c)) {:condition c}))))))

;; ── well-formedness ─────────────────────────────────────────────────────────

(defn- literal-problem
  [vocab k x]
  (let [a (lexicon/attribute-of vocab k)]
    (when (and a (some? x) (not (operand? x)) (not ((m/validator (:schema a)) x)))
      {:problem :not-a-value :key k :value x})))

(defn problems
  "What is wrong with condition `c` over entity or value shape `focus` in
   `vocab`, as data: a vector of `{:problem .. }`, empty when it is
   well-formed. `params`, when given, is the set of parameter names that may
   be bound; a `[:param p]` outside it is a problem. Every key compared must
   be an attribute of the shape it is compared at, every key crossed a
   reference, relation or embedding of it, and every literal a value of its
   attribute's schema. `[:before k]` and `:each-before` need to know what the
   focus was before: an entity knows by its id, and a value shape only where it
   is reached through a single embedding from something that knows."
  ([vocab focus c] (problems vocab focus c nil))
  ([vocab focus c params]
   (letfn [(traced? [focus t] (or (some? (id-key vocab focus)) t))
           (inner-traced [focus t k]
             (let [{:keys [via one?]} (crossing vocab focus k)]
               (boolean (and (= via :embedding) one? (traced? focus t)))))
           (here [focus k]
             (let [a (lexicon/attribute-of vocab k)]
               (cond (nil? a) [{:problem :no-attribute :key k :at focus}]
                     (not= (namespace k) (name focus)) [{:problem :not-here :key k :at focus}]
                     :else [])))
           (cross [focus k] (:to (crossing vocab focus k)))
           (operand-problems [focus t x]
             (cond
               (param? x) (if (and params (not (contains? params (second x))))
                            [{:problem :unknown-param :param (second x)}]
                            [])
               (form? :path x)
               (let [ks (vec (rest x))]
                 (if (empty? ks)
                   [{:problem :empty-path}]
                   (loop [f focus [k & more] ks]
                     (if (empty? more)
                       (here f k)
                       (if-let [t (cross f k)]
                         (recur t more)
                         [{:problem :not-crossable :key k :at f}])))))
               (form? :before x) (if (traced? focus t)
                                   (here focus (second x))
                                   [{:problem :before-without-identity :at focus}])
               (form? :+ x) (vec (mapcat #(operand-problems focus t %) (rest x)))
               :else []))
           (left [focus t k]
             (if (keyword? k) (here focus k) (operand-problems focus t k)))
           (walk [focus t c]
             (if (boolean? c)
               []
               (if-not (and (vector? c) (keyword? (first c)))
                 [{:problem :not-a-condition :condition c}]
                 (let [[op & args] c]
                   (case op
                     (:and :or) (vec (mapcat #(walk focus t %) args))
                     :not (if (= 1 (count args))
                            (walk focus t (first args))
                            [{:problem :arity :condition c}])
                     (:= :< :<= :> :>=)
                     (let [[k x] args]
                       (if (not= 2 (count args))
                         [{:problem :arity :condition c}]
                         (into (left focus t k)
                               (concat (operand-problems focus t x)
                                       (when (keyword? k) (some-> (literal-problem vocab k x) vector))))))
                     :in
                     (let [[k xs] args]
                       (cond
                         (not= 2 (count args)) [{:problem :arity :condition c}]
                         (operand? xs) (into (left focus t k) (operand-problems focus t xs))
                         (not (coll? xs)) [{:problem :not-a-collection :condition c}]
                         :else (into (left focus t k)
                                     (when (keyword? k)
                                       (keep #(literal-problem vocab k %) xs)))))
                     (:some :each-before)
                     (let [[k inner] args]
                       (if-let [to (and (= 2 (count args)) (cross focus k))]
                         (cond-> (walk to (if (= op :some) (inner-traced focus t k) false) inner)
                           (and (= op :each-before) (not (traced? focus t)))
                           (conj {:problem :before-without-identity :at focus}))
                         [{:problem :not-crossable :key k :at focus}]))
                     :at-most
                     (let [[n k inner] args]
                       (cond
                         (not (and (= 3 (count args)) (nat-int? n))) [{:problem :arity :condition c}]
                         :else (if-let [to (cross focus k)]
                                 (walk to (inner-traced focus t k) inner)
                                 [{:problem :not-crossable :key k :at focus}])))
                     [{:problem :unknown-operator :op op}])))))]
     (vec (walk focus false c)))))

;; ── normal form ─────────────────────────────────────────────────────────────

(defn- junction
  [op unit xs]
  (if (some #(= (not unit) %) xs)
    (not unit)
    (let [xs (->> xs
                  (mapcat #(if (form? op %) (rest %) [%]))
                  (remove #(= unit %))
                  distinct
                  (sort-by pr-str))]
      (case (count xs) 0 unit 1 (first xs) (into [op] xs)))))

(defn normalize
  "Condition `c` with constants folded and junctions flattened into one
   order, so two conditions that say the same compare equal. It changes
   nothing `holds?` answers."
  [c]
  (if (boolean? c)
    c
    (let [[op & args] c]
      (case op
        :and (junction :and true (map normalize args))
        :or (junction :or false (map normalize args))
        :not (let [x (normalize (first args))] (if (boolean? x) (not x) [:not x]))
        (:some :each-before) (let [[k inner] args
                                   x (normalize inner)]
                               (if (and (= op :some) (false? x)) false [op k x]))
        :at-most (let [[n k inner] args
                       x (normalize inner)]
                   (if (false? x) true [:at-most n k x]))
        c))))
