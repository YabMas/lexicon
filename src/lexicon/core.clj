(ns lexicon.core
  "A domain's vocabulary and the views taken over it, as Malli schemas.
   Generic: nothing here names a domain, a table or a query. This namespace
   is the whole library and requires only `malli.core`. It declares and
   never evaluates: it checks that a declaration is well-formed over the
   vocabulary, and reads declarations back as data; it reads no value,
   decides no condition and writes nothing.

   An entity is a Malli `:map` whose keys are qualified in one namespace, the
   entity's name, with an id key `<name>/id`. Entry properties carry what Malli
   has no word for:

     :lexicon/ref e         an id of entity `e`: a to-one reference; where the
                            entry's schema is a Malli collection of ids (`[:set
                            :int]`, `:vector`, `:sequential`), a stored
                            reference to many
     :lexicon/card [lo hi]  on a reference: how many values one entity holds,
                            `hi` a number or `:n`
     :lexicon/inverse [lo hi]
                            on a reference: how many entities hold one target
     :lexicon/while c       when the multiplicity applies; carried as written
     :lexicon/lifecycle m   on an enumerated attribute: `{:initial #{..} :edges
                            {from #{to ..}} :terminal #{..}}`, over its values
     :lexicon/parent true   on at most one reference: the entity containing
                            this one (see `graph`)
     :lexicon/many k        a relation: the entities whose reference `k` names
                            this one; always optional, as no row carries it.
                            Its schema is Malli's repetition, whose operator is
                            the cardinality: `[:* :int]` none or more, `:+` one
                            or more, `:?` at most one, `[:repeat {:min :max}
                            :int]`. A view nesting it supplies the element
                            schema
     :lexicon/derived [ks]  computed from `ks`, attributes of the same entity;
                            never stored. A symbol instead names the domain's
                            query `(q ?self ?value)` it is derived by
     :lexicon/kinds m       on a value naming one of a fixed set of kinds: the
                            map, keyed by kind, describing them. Constrains
                            nothing (see `graph`)

   A value shape is the same map with no identity: the map property
   `{:lexicon/value true}` and no id key. Its keys are qualified in one
   namespace, its name, and are attributes of the vocabulary as an entity's
   are. It may hold values, derived values and references to entities.
   Nothing refers to it, it has no parent and no relations: it is contained
   by being nested, as Malli nests any schema, in the attribute of whatever
   holds it (`[:order/address Address]`, or under `:maybe`, `:vector`, ..),
   and that attribute is described as embedding it (`:embeds`).

   A vocabulary is an immutable value built from an explicit list of entities
   and value shapes and checked as a closed graph. A view is an EQL vector
   over it, compiled into a Malli map schema (see `view`). Both read back as
   plain data (`describe`, `describe-view`).

   A view may carry a condition: a relation's `:where`, and a decision,
   whether a condition holds of what the view reads (see `view`). Both are
   opaque data here. Nothing in this namespace checks that a carried
   condition is well-formed or means anything; whoever evaluates it does.

   A domain (see `domain`) is a vocabulary with the behaviour declared beside
   its entities (queries, requirements, invariants, actions, consequences,
   obligations), the actors acting on it and its scenarios. They are literal
   data. Their conditions are carried as written; what is checked is that
   the words they name exist and that each has its shape. `describe-domain`
   reads it all back."
  (:require
   [malli.core :as m]))

(defn- fail
  [msg data]
  (throw (ex-info msg data)))

;; -----------------------------------------------------------------------------
;; Vocabulary
;; -----------------------------------------------------------------------------

(defn- cardinality
  "`{:min :max}` of a relation's repetition schema `s`, `:max` nil for none."
  [k s]
  (let [props (m/properties s)]
    (case (m/type s)
      :* {:min 0 :max nil}
      :+ {:min 1 :max nil}
      :? {:min 0 :max 1}
      :repeat {:min (:min props 0) :max (:max props)}
      (fail (str "relation " k " is no repetition (:*, :+, :?, :repeat)") {:key k :form (m/form s)}))))

(defn- value-shape?
  "Whether schema `s` is a map marked as a value shape."
  [s]
  (and (= :map (m/type s)) (contains? (m/properties s) :lexicon/value)))

(defn- embedded
  "The value shapes schema `s` nests, outermost only: `s` itself when it is
   one, else those of the schemas it is made of. A schema reached by name
   through a registry is not followed: a shape is embedded where its form
   is."
  [s]
  (if (value-shape? s)
    [s]
    (mapcat embedded
            (keep (fn [c]
                    (cond
                      (m/schema? c) c
                      (and (vector? c) (m/schema? (peek c))) (peek c)))
                  (m/children s)))))

(declare shape)

(def ^:private collection-types
  "The Malli collections a stored reference to many is spelled with."
  #{:set :vector :sequential})

(defn- multiplicity?
  "Whether `b` is a multiplicity `[min max]`: `min` a natural number, `max`
   a positive one or `:n` for no bound, and `min` not above `max`."
  [b]
  (and (vector? b) (= 2 (count b))
       (let [[lo hi] b]
         (and (nat-int? lo)
              (or (= :n hi) (pos-int? hi))
              (or (= :n hi) (<= lo hi))))))

(defn- multiplicity
  "The multiplicity entry `k` declares, checked for its shape: `:card` how
   many values one entity holds, `:inverse` how many entities hold one
   target, `:while` the condition under which they apply, carried as
   written. Only a reference has one, and a to-one reference holds at most
   one value."
  [k props kind]
  (let [{card :lexicon/card inverse :lexicon/inverse while :lexicon/while} props]
    (when (and (or card inverse) (not (#{:reference :references} kind)))
      (fail (str k " has a multiplicity, which only a reference has") {:key k}))
    (doseq [[p b] [[:lexicon/card card] [:lexicon/inverse inverse]]
            :when (some? b)]
      (when-not (multiplicity? b)
        (fail (str k "'s " p " is no [min max], min a natural number and max a positive one or :n, min not above max")
              {:key k p b})))
    (when (and card (= :reference kind) (not= 1 (second card)))
      (fail (str k " is a reference to one; its :lexicon/card holds at most one") {:key k :lexicon/card card}))
    (when (and (contains? props :lexicon/while) (not (or card inverse)))
      (fail (str k " has a :lexicon/while and no multiplicity for it to qualify") {:key k}))
    (cond-> {}
      card (assoc :card card)
      inverse (assoc :inverse inverse)
      (contains? props :lexicon/while) (assoc :while while))))

(defn- lifecycle
  "The lifecycle `lc` declared on attribute `k`, whose schema is `s`,
   checked against the values `s` enumerates: `{:initial #{..} :edges
   {from #{to ..}} :terminal #{..}}`, every state one of the values, and no
   edge out of a terminal state."
  [k s lc]
  (when-not (= :enum (m/type s))
    (fail (str k " has a lifecycle, which only an enumerated attribute has") {:key k}))
  (when-not (map? lc)
    (fail (str k "'s lifecycle is a map of :initial, :edges and :terminal") {:key k}))
  (when-let [bad (seq (remove #{:initial :edges :terminal :doc} (keys lc)))]
    (fail (str k "'s lifecycle takes no key " (vec bad)) {:key k :keys (vec bad)}))
  (let [values (set (m/children s))
        {:keys [initial edges terminal]} lc
        state-set? (fn [x] (and (set? x) (every? #(contains? values %) x)))]
    (when-not (and (state-set? initial) (seq initial))
      (fail (str k "'s lifecycle has :initial, a set of one or more of its values") {:key k :initial initial}))
    (when-not (and (map? edges) (every? #(contains? values %) (keys edges)) (every? state-set? (vals edges)))
      (fail (str k "'s lifecycle has :edges, from one of its values to a set of them") {:key k :edges edges}))
    (when-not (or (nil? terminal) (state-set? terminal))
      (fail (str k "'s lifecycle :terminal is a set of its values") {:key k :terminal terminal}))
    (when-let [exits (seq (filter #(seq (get edges %)) terminal))]
      (fail (str k "'s terminal states " (vec exits) " have edges out") {:key k :terminal (vec exits)}))
    (cond-> {:initial initial :edges edges :terminal (or terminal #{})}
      (:doc lc) (assoc :doc (:doc lc)))))

(defn- callers-properties
  "The properties of an entry that are not Lexicon's or Malli's `:optional`:
   the caller's, carried as written."
  [props]
  (not-empty (into {} (remove (fn [[p _]] (or (= :optional p) (= "lexicon" (namespace p))))) props)))

(defn- derivation
  [k d]
  (cond
    (symbol? d) {:derived-by d}
    (and (sequential? d) (every? qualified-keyword? d)) {:derived (vec d)}
    :else (fail (str k "'s :lexicon/derived is a vector of attributes or the symbol naming a query") {:key k :derived d})))

(defn- attribute
  [k props v]
  (let [s (m/schema v)
        optional? (boolean (:optional props))
        mine (callers-properties props)]
    (when (and (:lexicon/lifecycle props) (or (:lexicon/ref props) (:lexicon/many props)))
      (fail (str k " has a lifecycle, which only an enumerated attribute has") {:key k}))
    (cond->
     (cond
       (:lexicon/many props)
       (do (when-not optional?
             (fail (str "relation " k " is not an optional key") {:key k}))
           (merge {:key k :kind :relation :join (:lexicon/many props) :schema s}
                  (cardinality k s)))

       (and (:lexicon/ref props) (collection-types (m/type s)))
       (do (when (:lexicon/parent props)
             (fail (str k " refers to many; a parent is one") {:key k}))
           (merge {:key k :kind :references :to (:lexicon/ref props) :optional? optional? :schema s}
                  (multiplicity k props :references)))

       (:lexicon/ref props)
       (merge {:key k :kind :reference :to (:lexicon/ref props)
               :parent? (boolean (:lexicon/parent props))
               :nullable? (= :maybe (m/type s)) :optional? optional? :schema s}
              (multiplicity k props :reference))

       :else
       (let [embeds (vec (distinct (map (comp :name shape) (embedded s))))]
         (multiplicity k props :value)
         (cond-> {:key k :kind :value :optional? optional? :schema s}
           (contains? props :lexicon/derived) (merge (derivation k (:lexicon/derived props)))
           (:lexicon/kinds props) (assoc :kinds (:lexicon/kinds props))
           (:lexicon/lifecycle props) (assoc :lifecycle (lifecycle k s (:lexicon/lifecycle props)))
           (seq embeds) (assoc :embeds embeds))))
      mine (assoc :properties mine))))

(defn- shape
  "The description of entity or value shape `schema`: `{:name :schema :attrs
   :order}`, and for an entity its `:id`."
  [schema]
  (let [s (m/schema schema)]
    (when-not (= :map (m/type s))
      (fail "an entity is a :map schema; a sum-type entity is not supported yet"
            {:form (m/form s)}))
    (let [order (mapv first (m/children s))
          attrs (into {} (map (fn [[k p v]] [k (attribute k p v)])) (m/children s))
          ids (filter #(= "id" (name %)) order)
          derived (fn [e]
                    (doseq [k order
                            d (:derived (attrs k))]
                      (when-not (contains? attrs d)
                        (fail (str k " is derived from " d ", which is no attribute of " e) {:key k :from d}))))]
      (if (value-shape? s)
        (let [ns (some-> (first order) namespace)
              v (keyword ns)
              strays (remove #(= ns (namespace %)) order)
              unheld (filter #(or (= :relation (:kind (attrs %))) (:parent? (attrs %))) order)]
          (when-not (true? (:lexicon/value (m/properties s)))
            (fail ":lexicon/value is true, or is left out" {:form (m/form s)}))
          (when-not ns
            (fail "a value shape has at least one key, qualified in its name" {:keys order}))
          (when (seq strays)
            (fail (str "a value shape's keys are in its namespace " ns) {:value v :keys (vec strays)}))
          (when (seq ids)
            (fail (str "value shape " v " has an id key; what has identity is an entity, declared without :lexicon/value")
                  {:value v :keys (vec ids)}))
          (when (seq unheld)
            (fail (str "value shape " v " has a parent or a relation; it is contained by being nested, and nothing refers to it")
                  {:value v :keys (vec unheld)}))
          (derived v)
          {:name v :schema s :attrs attrs :order order})
        (let [id (first ids)]
          (when-not (and (= 1 (count ids)) (namespace id))
            (fail "an entity has exactly one qualified key named id; a shape with no identity is marked {:lexicon/value true}"
                  {:ids (vec ids)}))
          (let [ns (namespace id)
                e (keyword ns)
                strays (remove #(= ns (namespace %)) order)
                parents (filter (comp :parent? attrs) order)]
            (when (seq strays)
              (fail (str "an entity's keys are in its namespace " ns) {:entity e :keys (vec strays)}))
            (when (next parents)
              (fail (str e " has more than one parent reference") {:entity e :keys (vec parents)}))
            (derived e)
            {:name e :id id :schema s :attrs attrs :order order}))))))

(defn- relation-target
  [{:keys [join]}]
  (keyword (namespace join)))

(defn vocabulary
  "The vocabulary of `schemas`, each an entity or a value shape. Throws for
   a name declared twice, a reference to anything but an entity it can see,
   a relation whose join is not a reference of an entity back to the entity
   declaring it, two relations joining on the same reference, or an
   attribute embedding a value shape that is not, form for form, one it can
   see.

   `opts` names it and says which other vocabularies it refers to:

     (vocabulary [Customer Login] {:name :shop :uses [web/vocabulary]})

   A vocabulary sees its own shapes and those of the vocabularies it
   `:uses`, directly: a reference may name an entity of one, an attribute
   may embed a value shape of one, a view over this vocabulary may read
   through such a reference. It does not see what they in turn use. A shape's
   name belongs to one vocabulary: declaring one a used vocabulary already
   declares throws. The used vocabularies are not changed and know nothing
   of this one."
  ([schemas] (vocabulary schemas nil))
  ([schemas {:keys [name uses] :as opts}]
   (when-let [bad (seq (remove #{:name :uses} (keys opts)))]
     (fail (str "a vocabulary takes no option " (vec bad)) {:options opts}))
   (when-not (or (nil? name) (keyword? name))
     (fail "a vocabulary is named by a keyword" {:name name}))
   (doseq [u uses]
     (when-not (and (map? u) (contains? u ::entities))
       (fail "a vocabulary uses vocabularies" {:uses u})))
   (let [index (reduce (fn [acc e]
                         (when (acc (:name e))
                           (fail (str (if (and (:id e) (:id (acc (:name e)))) "entity " "") (:name e) " is declared twice")
                                 {:entity (:name e)}))
                         (doseq [u uses]
                           (when (or (get-in u [::entities (:name e)]) (get-in u [::values (:name e)]))
                             (fail (str (:name e) " belongs to vocabulary " (::name u) ", which this one uses; a name has one owner")
                                   {:entity (:name e) :owner (::name u)})))
                         (assoc acc (:name e) e))
                       {}
                       (map shape schemas))
         seen (merge (into {} (mapcat (fn [u] (concat (::entities u) (::values u)))) uses) index)]
     (doseq [{e :name attrs :attrs} (vals index)
             a (vals attrs)]
       (case (:kind a)
         (:reference :references)
         (let [t (seen (:to a))]
           (when-not t
             (fail (str (:key a) " refers to " (:to a) ", which is not in the vocabulary or one it uses")
                   {:key (:key a) :to (:to a)}))
           (when-not (:id t)
             (fail (str (:key a) " refers to " (:to a) ", a value shape: it has no identity to refer to and is nested instead")
                   {:key (:key a) :to (:to a)})))

         :relation
         (let [t (seen (relation-target a))
               j (get-in t [:attrs (:join a)])]
           (when-not (and (:id t) (= :reference (:kind j)) (= e (:to j)))
             (fail (str "relation " (:key a) " joins on " (:join a) ", which is no reference to " e)
                   {:key (:key a) :join (:join a)})))

         :value
         (doseq [s (embedded (:schema a))
                 :let [n (:name (shape s))
                       declared (seen n)]]
           (when-not (and declared (= (m/form s) (m/form (:schema declared))))
             (fail (str (:key a) " embeds value shape " n ", which is not the one in the vocabulary")
                   {:key (:key a) :value n})))))
     (doseq [[join ks] (group-by :join (for [{:keys [attrs]} (vals index)
                                             a (vals attrs)
                                             :when (= :relation (:kind a))]
                                         a))
             :when (next ks)]
       (fail (str "relations " (mapv :key ks) " both join on " join) {:join join :keys (mapv :key ks)}))
     {::name name
      ::uses (vec uses)
      ::entities (into {} (filter (comp :id val)) index)
      ::values (into {} (remove (comp :id val)) index)
      ::seen seen})))

(defn name-of
  "The name `vocab` was given, or nil."
  [vocab]
  (::name vocab))

(defn uses
  "The vocabularies `vocab` refers to, as given."
  [vocab]
  (::uses vocab))

(defn entities
  "Entity name -> `{:name :id :schema :attrs :order}` for every entity of
   `vocab`; `:order` is its keys as declared."
  [vocab]
  (::entities vocab))

(defn value-shapes
  "Value shape name -> `{:name :schema :attrs :order}` for every value shape
   of `vocab`: as an entity's description, with no `:id`."
  [vocab]
  (::values vocab))

(defn entity-named
  "The entity named `e` that `vocab` sees, its own or one of a vocabulary it
   uses; throws for none."
  [vocab e]
  (or (let [x (get-in vocab [::seen e])] (when (:id x) x))
      (fail (str "no entity " e " in the vocabulary") {:entity e})))

(defn shape-named
  "The entity or value shape named `n` that `vocab` sees; throws for none."
  [vocab n]
  (or (get-in vocab [::seen n])
      (fail (str "no entity or value shape " n " in the vocabulary") {:entity n})))

(defn attribute-of
  "The description of attribute `k` as `vocab` sees it, an entity's or a
   value shape's, its own or of a vocabulary it uses, or nil."
  [vocab k]
  (when (qualified-keyword? k)
    (get-in vocab [::seen (keyword (namespace k)) :attrs k])))

(defn registry
  "The words of `vocab` as a Malli registry: each attribute's key to the
   schema it was declared with, an entity's and a value shape's alike, and
   each named view of `named` (maps as `views` gives) to that view. Merged
   over Malli's own schemas, it lets a schema be written in those words: an
   attribute where one value passes, a view where a shape does:

     (m/schema [:=> [:cat :shelf/id] :desk/shelf-label]
               {:registry (merge (m/default-schemas) (registry vocab desk))})

   A reference's schema is that of the id it holds, and a relation's the
   repetition of ids it was declared with; a view nesting either says what
   is read through it. Throws for a view name given twice."
  [vocab & named]
  (reduce (fn [acc [k v]]
            (when (contains? acc k)
              (fail (str "view " k " is named twice") {:view k}))
            (assoc acc k v))
          (into {}
                (for [shapes [(::entities vocab) (::values vocab)]
                      {:keys [attrs]} (vals shapes)
                      [k a] attrs]
                  [k (:schema a)]))
          (mapcat seq named)))

(defn reach
  "The one to-one reference of entity or value shape `from` that reaches
   attribute `k` of another entity. Throws when none does or more than one
   does: a second reference to the same entity is reached by nesting it
   instead."
  [vocab from k]
  (let [target (keyword (namespace k))
        {:keys [attrs order]} (shape-named vocab from)
        refs (filter #(and (= :reference (:kind %)) (= target (:to %)))
                     (map attrs order))]
    (case (count refs)
      1 (first refs)
      0 (fail (str from " reaches no " k) {:entity from :key k})
      (fail (str from " reaches " k " through " (mapv :key refs) "; nest the one meant")
            {:entity from :key k :through (mapv :key refs)}))))

(defn graph
  "The entities of the vocabulary and the references between them, as one
   value (`describe` gives every attribute, and the value shapes).

   `:entities` maps each entity name to its `:parent`, the entity its parent
   reference names or nil for a root, and, where it has any, `:kinds`: value
   key -> the map its `:lexicon/kinds` gives.

   `:edges` has one edge per reference of an entity: `{:entity e :key k
   :refers-to t :parent? bool}`, and `:many? true` on a stored reference to
   many. Where a relation of `t` joins on it, the
   edge carries `:relation {:name :min :max}`, the relation's key and
   cardinality: the edge walked from `t` back to `e`."
  [vocab]
  (let [es (vals (entities vocab))
        relations (into {}
                        (for [{:keys [attrs order]} es
                              k order
                              :let [a (attrs k)]
                              :when (= :relation (:kind a))]
                          [(:join a) {:name k :min (:min a) :max (:max a)}]))]
    {:entities (into {}
                     (for [{:keys [name attrs order]} es]
                       [name (let [as (map attrs order)
                                   kinds (into {} (keep #(when (:kinds %) [(:key %) (:kinds %)])) as)]
                               (cond-> {:parent (some #(when (:parent? %) (:to %)) as)}
                                 (seq kinds) (assoc :kinds kinds)))]))
     :edges (vec (for [{:keys [name attrs order]} es
                       k order
                       :let [a (attrs k)]
                       :when (#{:reference :references} (:kind a))]
                   (cond-> {:entity name :key k :refers-to (:to a) :parent? (boolean (:parent? a))}
                     (= :references (:kind a)) (assoc :many? true)
                     (relations k) (assoc :relation (relations k)))))}))

(defn- attribute-data
  [a]
  (let [form (m/form (:schema a))]
    (cond->
     (case (:kind a)
       :reference {:key (:key a) :kind :ref :to (:to a) :parent? (:parent? a)
                   :nullable? (:nullable? a) :optional? (:optional? a) :schema form}
       :references {:key (:key a) :kind :refs :to (:to a) :optional? (:optional? a) :schema form}
       :relation {:key (:key a) :kind :many :to (relation-target a) :join (:join a)
                  :min (:min a) :max (:max a) :schema form}
       :value (cond-> {:key (:key a) :kind (if (or (:derived a) (:derived-by a)) :derived :stored)
                       :optional? (:optional? a) :schema form}
                (:derived a) (assoc :from (:derived a))
                (:derived-by a) (assoc :query (:derived-by a))
                (:kinds a) (assoc :kinds (:kinds a))
                (:lifecycle a) (assoc :lifecycle (:lifecycle a))
                (:embeds a) (assoc :embeds (:embeds a))))
      (:card a) (assoc :card (:card a))
      (:inverse a) (assoc :inverse (:inverse a))
      (contains? a :while) (assoc :while (:while a))
      (:properties a) (assoc :properties (:properties a)))))

(defn describe
  "The whole vocabulary as plain data, for a tool that draws it or checks
   code against it: nothing in it is a schema object, and it prints and
   reads back as EDN wherever the declared schemas' own forms do.

     {:entities {e {:id k :parent e'-or-nil :attributes [a ..]}}
      :values   {v {:attributes [a ..]}}}

   `:attributes` are in declared order, each `{:key k :kind kind :schema
   form}` and, by kind:

     :stored   a value held: `:optional?`; `:kinds` where it names one of a
               fixed set; `:lifecycle` where it has one; `:embeds`, the
               value shapes its schema nests
     :derived  a value computed: `:from`, the attributes it is computed
               from, or `:query`, the query it is derived by; `:optional?`,
               and `:kinds`, `:embeds` as a stored one
     :ref      a to-one reference: `:to` the entity, `:parent?`,
               `:nullable?`, `:optional?`
     :refs     a stored reference to many: `:to` the entity, `:optional?`
     :many     a relation: `:to` the entity, `:join` its reference back,
               `:min` and `:max` (nil for none)

   A reference may add `:card`, `:inverse` and `:while`, its multiplicity.
   Any attribute may add `:properties`, the entry's properties that are
   neither Lexicon's nor `:optional`: the caller's, as written."
  [vocab]
  (let [attributes (fn [{:keys [attrs order]}] (mapv (comp attribute-data attrs) order))]
    {:entities (into {}
                     (for [{:keys [name id attrs order] :as e} (vals (entities vocab))]
                       [name {:id id
                              :parent (some #(when (:parent? (attrs %)) (:to (attrs %))) order)
                              :attributes (attributes e)}]))
     :values (into {}
                   (for [{:keys [name] :as v} (vals (value-shapes vocab))]
                     [name {:attributes (attributes v)}]))}))

;; -----------------------------------------------------------------------------
;; Views
;; -----------------------------------------------------------------------------

(defn view?
  "Whether `x` is a view."
  [x]
  (and (m/schema? x) (contains? (m/properties x) ::root)))

(defn root-of
  "The entity or value shape view `v` is rooted at."
  [v]
  (::root (m/properties v)))

(defn items-of
  "What view `v` selects, as data: one item per key, in order. An item is
   `{:key k :kind kind}` and, by kind:

     :own   an attribute of the root
     :path  `:via`, the root's reference it is reached through
     :one   a nested to-one: `:nullable?`, `:items`
     :many  a nested relation: `:join` (the child's reference back),
            `:params` (EQL parameters), `:items`
     :refs  a nested stored reference to many: `:items`
     :holds a decision: `:criteria`, the condition as written, read as
            whether it holds"
  [v]
  (::items (m/properties v)))

(defn- nilable
  [s]
  (if (= :maybe (m/type s)) s (m/schema [:maybe s])))

(def ^:private relation-params #{:where :order-by :limit})

(declare view)

(defn- element
  "`[k item schema optional?]` for each key selection element `el` adds."
  [vocab root el]
  (cond
    (keyword? el) (element vocab root [el {}])

    (and (vector? el) (keyword? (first el)) (<= (count el) 2) (map? (get el 1 {})))
    (let [[k {:keys [optional]}] el
          a (attribute-of vocab k)]
      (when-not a
        (fail (str root " has no attribute " k) {:entity root :key k}))
      (when (= :relation (:kind a))
        (fail (str k " is a relation; select it by nesting") {:key k}))
      (if (= root (keyword (namespace k)))
        [[k {:key k :kind :own} (:schema a) (boolean optional)]]
        (let [r (reach vocab root k)]
          [[k {:key k :kind :path :via (:key r)}
            (cond-> (:schema a) (:nullable? r) nilable)
            (boolean optional)]])))

    (and (seq? el) (keyword? (first el)) (map? (second el)) (contains? (second el) :holds))
    (let [[k {c :holds :as params}] el]
      (when (attribute-of vocab k)
        (fail (str k " is an attribute; a decision is read under a key of its own") {:key k}))
      (when-let [bad (seq (remove #{:holds} (keys params)))]
        (fail (str "a decision takes no parameter " (vec bad)) {:key k :params params}))
      [[k {:key k :kind :holds :criteria c} (m/schema :boolean) false]])

    (view? el)
    (do (when-not (= root (root-of el))
          (fail (str "a view of " (root-of el) " spliced into a view of " root)
                {:entity root :spliced (root-of el)}))
        (map (fn [item [k props s]] [k item s (boolean (:optional props))])
             (items-of el)
             (m/children el)))

    (map? el)
    (for [[jk sub] el
          :let [[k params] (if (seq? jk) [(first jk) (or (second jk) {})] [jk {}])
                a (attribute-of vocab k)]]
      (do (when-not (and a (= root (keyword (namespace k))))
            (fail (str root " has no attribute " k) {:entity root :key k}))
          (when-let [bad (seq (remove relation-params (keys params)))]
            (fail (str k " takes no parameter " (vec bad)) {:key k :params params}))
          (case (:kind a)
            :reference
            (let [v (view vocab sub (:to a))]
              (when (seq params)
                (fail (str k " is a reference; parameters are a relation's") {:key k :params params}))
              [k {:key k :kind :one :nullable? (:nullable? a) :items (items-of v)}
               (cond-> v (:nullable? a) nilable)
               false])

            :references
            (let [v (view vocab sub (:to a))]
              (when (seq params)
                (fail (str k " is a stored reference to many; parameters are a relation's") {:key k :params params}))
              [k {:key k :kind :refs :items (items-of v)} (m/schema [:vector v]) false])

            :relation
            (let [v (view vocab sub (relation-target a))
                  ;; A filtered or cut relation promises no cardinality.
                  bounds (when-not (or (:where params) (:limit params))
                           (cond-> {}
                             (pos? (:min a)) (assoc :min (:min a))
                             (:max a) (assoc :max (:max a))))]
              [k {:key k :kind :many :join (:join a) :params params :items (items-of v)}
               (m/schema (if (seq bounds) [:vector bounds v] [:vector v]))
               false])

            (fail (str k " is not a reference or a relation; it cannot be nested") {:key k}))))

    :else
    (fail (str "not a selection element: " (pr-str el)) {:entity root :element el})))

(defn- first-key
  [el]
  (cond
    (keyword? el) el
    (vector? el) (first el)
    (view? el) (keyword (name (root-of el)) "id")
    (map? el) (let [jk (ffirst el)] (if (seq? jk) (first jk) jk))))

(defn view
  "The view `selection`, an EQL vector, describes over `vocab`, rooted at
   `root`, an entity or a value shape, or by default at the one of the
   first key it names.

     :shelf/label                      an attribute of the root, required
     [:shelf/label {:optional true}]   the same, optional
     :library/name                     another entity's attribute, reached
                                       through the root's one reference to it;
                                       nil when that reference is nullable
     {:shelf/library [..]}             a to-one reference, nested
     {:shelf/books [..]}               a relation, as a vector of nested views,
                                       bounded by its cardinality unless
                                       :where or :limit narrow it
     {'(:shelf/books {:order-by [..]}) [..]}
                                       the same, with EQL parameters: :where
                                       and :order-by over the child's
                                       attributes, :limit children per parent;
                                       each is carried as written and not
                                       checked
     '(::k {:holds c})                 a decision: whether condition `c` holds
                                       of the root, read as a boolean under a
                                       key that is no attribute; `c` is carried
                                       as written and not checked
     another view of the same root     its keys, spliced in

   An attribute embedding a value shape is selected whole, as any value is.
   A later element replaces an earlier one for the same key. Throws, here,
   for anything the vocabulary does not reach."
  ([vocab selection]
   (view vocab selection (some-> (first-key (first selection)) namespace keyword)))
  ([vocab selection root]
   (shape-named vocab root)
   (let [elements (mapcat #(element vocab root %) selection)
         ;; First-seen order of keys, last-seen element for each: a map alone
         ;; loses the order past eight keys.
         order (distinct (map first elements))
         chosen (into {} (map (fn [[k item s optional?]] [k [item s optional?]])) elements)]
     (m/schema
      (into [:map {::root root ::items (mapv #(first (chosen %)) order)}]
            (map (fn [k] (let [[_ s optional?] (chosen k)]
                           [k (if optional? {:optional true} {}) s])))
            order)))))

;; A name's namespace says what the name is: an entity's or a value shape's
;; makes it an attribute, any other makes it a view some use takes.
(defn views
  "The views `named` declares over `vocab`: a map from a name to a selection
   (see `view`; rooted by its first key) or to a view already made, returned
   as the map from each name to its view.

     (views vocab {:desk/shelf-label [:shelf/id :shelf/label]
                   :desk/home        (view vocab [:address/city] :address)})

   A name is a qualified keyword whose namespace is no entity and no value
   shape of the vocabulary: those namespaces hold attributes, and a view is
   named for the use that takes it. The name is the view's whole identity,
   as an attribute's key is its: two uses may each have a `summary`
   (`:desk/summary`, `:catalogue/summary`) and neither is the other. Throws
   for a name that is not one, and for whatever `view` throws."
  [vocab named]
  (into {}
        (for [[k sel] named]
          (do (when-not (qualified-keyword? k)
                (fail (str "a view is named by a qualified keyword, not " (pr-str k)) {:view k}))
              (let [n (keyword (namespace k))]
                (when (get-in vocab [::seen n])
                  (fail (str "view " k " is named in the namespace of " n
                             ", which holds its attributes; name it for the use that takes it")
                        {:view k :shape n})))
              [k (if (view? sel) sel (view vocab sel))]))))

(defn- nested-view
  "The view inside a view entry's schema: itself, or under `:maybe` or
   `:vector`; nil for an entry that nests none."
  [s]
  (cond
    (view? s) s
    (#{:maybe :vector} (m/type s)) (recur (last (m/children s)))))

(defn describe-view
  "What view `v` reads, as plain data, for a tool tracing which code reads
   what:

     :root        the entity or value shape it is rooted at
     :attributes  every attribute it selects, at any depth, in selection
                  order: the root's own, those read through a reference,
                  each nested reference and relation and what is selected
                  inside it. A decision is no attribute and is not among
                  them
     :crossed     the references it reads through without selecting them:
                  the `:via` of each attribute of another entity
     :entities    the root, then every entity it reaches, by a path or by
                  nesting, in the order reached
     :items       `items-of`, the selection as a tree"
  [v]
  (letfn [(walk [v]
            (mapcat (fn [{:keys [key kind via]} [_ _ s]]
                      (case kind
                        :own [[:attribute key]]
                        :path [[:crossed via] [:entity (keyword (namespace key))] [:attribute key]]
                        :holds []
                        (:one :many :refs) (let [inner (nested-view s)]
                                       (into [[:attribute key] [:entity (root-of inner)]] (walk inner)))))
                    (items-of v)
                    (m/children v)))]
    (let [found (walk v)
          of (fn [tag] (vec (distinct (keep (fn [[t x]] (when (= tag t) x)) found))))]
      {:root (root-of v)
       :attributes (of :attribute)
       :crossed (of :crossed)
       :entities (vec (distinct (cons (root-of v) (of :entity))))
       :items (items-of v)})))

;; -----------------------------------------------------------------------------
;; Behaviour: what may be done with the words
;; -----------------------------------------------------------------------------

;; A domain is a vocabulary with the behaviour declared beside its entities,
;; the actors who act on it and the scenarios that say what it is for. Every
;; condition in it is carried as written. What is checked is only that the
;; words a declaration names in its structural slots exist (attributes,
;; entities, lifecycle states, actions, requirements, queries, actors, views)
;; and that each declaration has its shape.

(def ^:private behaviour-keys
  #{:lexicon/behaviour :lexicon/doc :lexicon/queries :lexicon/requirements :lexicon/actions
    :lexicon/consequences :lexicon/obligations :lexicon/invariants})

(defn- lvar? [x] (and (symbol? x) (= \? (first (name x)))))
(defn- blank? [x] (= '_ x))
(defn- clauses? [x] (vector? x))

(defn- shape-problems
  "Problems of item `x` against its required and optional keys: `req` maps
   each required key to a predicate and a description, `opt` each optional
   one."
  [where x req opt]
  (if-not (map? x)
    [{:problem :not-a-map :at where :value x}]
    (concat
     (for [[k [ok? what]] req
           :when (not (and (contains? x k) (ok? (get x k))))]
       {:problem :bad-key :at where :key k :wants what})
     (for [[k [ok? what]] opt
           :when (and (contains? x k) (not (ok? (get x k))))]
       {:problem :bad-key :at where :key k :wants what}))))

(defn- domain-shapes
  "The schema `[:schema s]` names, compiled over the vocabulary's words and
   the domain's named values; nil when it compiles, else the message."
  [registry s]
  (try (m/schema s {:registry registry}) nil
       (catch Exception e (ex-message e))))

(defn- input-problems
  [{:keys [vocab registry]} where input]
  (if-not (and (vector? input)
               (every? #(and (vector? %) (= 3 (count %)) (keyword? (first %)) (lvar? (second %)) (vector? (nth % 2)))
                       input))
    [{:problem :bad-input :at where :wants "[[key ?var domain] ..]"}]
    (concat
     (for [[k n] (frequencies (map first input)) :when (> n 1)]
       {:problem :input-key-twice :at where :key k})
     (for [[k _ [tag x :as d]] input
           p (case tag
               (:ref :maybe-ref :mint :refs :pairs)
               (when-not (get-in vocab [::entities x])
                 [{:problem :unknown-entity :at where :input k :entity x}])
               :one-of (when-not (attribute-of vocab x)
                         [{:problem :unknown-attribute :at where :input k :attribute x}])
               :schema (when-let [msg (domain-shapes registry x)]
                         [{:problem :bad-schema :at where :input k :schema x :message msg}])
               [{:problem :unknown-input-domain :at where :input k :domain d}])]
       p))))

(defn- lifecycle-of [vocab a] (:lifecycle (attribute-of vocab a)))

(defn- states [x] (if (set? x) x #{x}))

(defn- move-problems
  "A move `[from to]` (or a set of them) of attribute `a`: `a` has a
   lifecycle, every literal state is one of its values, and an edge between
   two literal states that are not the same is declared."
  [vocab where a mv]
  (let [lc (lifecycle-of vocab a)
        pairs (if (set? mv) mv #{mv})]
    (cond
      (nil? (attribute-of vocab a)) [{:problem :unknown-attribute :at where :attribute a}]
      (nil? lc) [{:problem :moves-no-lifecycle :at where :attribute a}]
      (not (every? #(and (vector? %) (= 2 (count %))) pairs))
      [{:problem :bad-move :at where :attribute a :wants "[from to], or a set of them"}]
      :else
      (let [values (into (set (keys (:edges lc))) (concat (:initial lc) (:terminal lc) (mapcat val (:edges lc))))]
        (for [[f t] pairs
              p (concat
                 (for [s (concat (if (lvar? f) [] (states f)) (if (lvar? t) [] [t]))
                       :when (not (contains? values s))]
                   {:problem :unknown-state :at where :attribute a :state s})
                 (for [s (if (lvar? f) [] (states f))
                       :when (and (not (lvar? t)) (not= s t) (contains? values s) (contains? values t)
                                  (not (contains? (get-in lc [:edges s]) t)))]
                   {:problem :undeclared-edge :at where :attribute a :from s :to t}))]
          p)))))

(defn- moves-problems
  [vocab where moves]
  (if-not (and (map? moves) (every? (fn [[e am]] (and (lvar? e) (map? am))) moves))
    [{:problem :bad-moves :at where :wants "{?e {attribute [from to]}}"}]
    (for [[_ am] moves, [a mv] am, p (move-problems vocab where a mv)] p)))

(defn- effect-problems
  [{:keys [vocab] :as ctx} where effects]
  (if-not (vector? effects)
    [{:problem :bad-effects :at where :wants "a vector of effects"}]
    (for [[op & args :as e] effects
          p (let [attr (fn [a] (when-not (attribute-of vocab a) [{:problem :unknown-attribute :at where :attribute a}]))
                  kind (fn [k] (when-not (get-in vocab [::entities k]) [{:problem :unknown-entity :at where :entity k}]))]
              (if-not (vector? e)
                [{:problem :bad-effect :at where :effect e}]
                (case op
                  (:set :add :remove) (if (= 3 (count args)) (attr (second args)) [{:problem :bad-effect :at where :effect e}])
                  :retract (if (= 2 (count args)) (attr (second args)) [{:problem :bad-effect :at where :effect e}])
                  :move (if (= 3 (count args))
                          (move-problems vocab where (second args) (nth args 2))
                          [{:problem :bad-effect :at where :effect e}])
                  :create (let [[_ k attrs] args]
                            (if-not (and (= 3 (count args)) (map? attrs))
                              [{:problem :bad-effect :at where :effect e}]
                              (or (kind k)
                                  (for [a (keys attrs)
                                        :when (not (and (qualified-keyword? a) (= (name k) (namespace a)) (attribute-of vocab a)))]
                                    {:problem :not-an-attribute-of :at where :entity k :attribute a}))))
                  :delete (if (= 2 (count args)) (kind (second args)) [{:problem :bad-effect :at where :effect e}])
                  (:for-each :when) (if (clauses? (first args))
                                      (effect-problems ctx where (vec (rest args)))
                                      [{:problem :bad-effect :at where :effect e}])
                  [{:problem :unknown-effect :at where :effect e}])))]
      p)))

(defn- call-problems
  "Each call `(name arg ..)` of `calls` names a requirement and gives it as
   many arguments as it takes."
  [{:keys [requirements]} where calls]
  (if-not (and (vector? calls) (every? seq? calls))
    [{:problem :bad-requires :at where :wants "[(requirement arg ..) ..]"}]
    (for [[nm & args] calls
          :let [r (get requirements nm)]
          p (cond (nil? r) [{:problem :unknown-requirement :at where :requirement nm}]
                  (not= (count args) (count (:params r)))
                  [{:problem :requirement-arity :at where :requirement nm :takes (count (:params r)) :given (count args)}])]
      p)))

(defn- actors-of [by] (if (set? by) by #{by}))

(defn- action-problems
  [{:keys [actors] :as ctx} a]
  (let [where [:action (:name a)]
        vocab (:vocab ctx)]
    (concat
     (shape-problems where a
                     {:name [qualified-keyword? "a qualified keyword"]
                      :by [#(and (seq (actors-of %)) (every? keyword? (actors-of %))) "an actor, or a set of them"]
                      :input [vector? "[[key ?var domain] ..]"]}
                     {:where [clauses? "clauses"] :requires [vector? "requirement calls"]
                      :moves [map? "moves"] :effects [vector? "effects"] :cases [vector? "named outcomes"]
                      :refusal [keyword? "a keyword"] :doc [string? "a string"]})
     (when (map? a)
       (concat
        (for [b (actors-of (:by a)) :when (and (keyword? b) (not (contains? actors b)))]
          {:problem :unknown-actor :at where :actor b})
        (when (vector? (:input a)) (input-problems ctx where (:input a)))
        (when (contains? a :requires) (call-problems ctx where (:requires a)))
        (when (contains? a :moves) (moves-problems vocab where (:moves a)))
        (when (contains? a :effects) (effect-problems ctx where (:effects a)))
        (when (vector? (:cases a))
          (for [c (:cases a)
                p (let [cw (conj where (:case c))]
                    (concat
                     (shape-problems cw c {:case [string? "a string"] :where [clauses? "clauses"]}
                                     {:requires [vector? "requirement calls"] :moves [map? "moves"]
                                      :effects [vector? "effects"] :doc [string? "a string"]})
                     (when (map? c)
                       (concat (when (contains? c :requires) (call-problems ctx cw (:requires c)))
                               (when (contains? c :moves) (moves-problems vocab cw (:moves c)))
                               (when (contains? c :effects) (effect-problems ctx cw (:effects c)))))))]
            p)))))))

(defn- trigger-problems
  [{:keys [vocab actions]} where t]
  (let [[tag & args] (when (vector? t) t)]
    (case tag
      :completed (let [[an pat] args]
                   (cond (not (contains? actions an)) [{:problem :unknown-action :at where :action an}]
                         (and (some? pat) (not (map? pat))) [{:problem :bad-trigger :at where :trigger t}]
                         :else (for [k (keys pat)
                                     :when (and (keyword? k) (not (some #(= k (first %)) (:input (get actions an)))))]
                                 {:problem :not-an-input-of :at where :action an :key k})))
      :becomes (let [[e a st] args, lc (lifecycle-of vocab a)]
                 (cond (not (lvar? e)) [{:problem :bad-trigger :at where :trigger t}]
                       (nil? lc) [{:problem :becomes-no-lifecycle :at where :attribute a}]
                       :else (let [values (into (set (keys (:edges lc))) (concat (:initial lc) (mapcat val (:edges lc))))]
                               (for [s (states st) :when (not (contains? values s))]
                                 {:problem :unknown-state :at where :attribute a :state s}))))
      :created (let [[e k] args]
                 (cond (not (lvar? e)) [{:problem :bad-trigger :at where :trigger t}]
                       (not (get-in vocab [::entities k])) [{:problem :unknown-entity :at where :entity k}]))
      :passes (let [[e a] args]
                (cond (not (lvar? e)) [{:problem :bad-trigger :at where :trigger t}]
                      (not (attribute-of vocab a)) [{:problem :unknown-attribute :at where :attribute a}]))
      [{:problem :unknown-trigger :at where :trigger t}])))

(defn- input-keys [action] (set (map first (:input action))))

(defn- owes-problems
  [{:keys [actions]} where owes]
  (if-not (and (vector? owes) (seq owes) (every? #(and (vector? %) (= 2 (count %)) (map? (second %))) owes))
    [{:problem :bad-owes :at where :wants "[[action {input-key term}] ..]"}]
    (for [[an in] owes
          p (if-let [a (get actions an)]
              (for [k (keys in) :when (not (contains? (input-keys a) k))]
                {:problem :not-an-input-of :at where :action an :key k})
              [{:problem :unknown-action :at where :action an}])]
      p)))

(defn- item-problems
  "The problems of every behaviour item, by its kind."
  [{:keys [vocab actors] :as ctx} kind x]
  (case kind
    :lexicon/queries
    (let [where [:query (:name x)]]
      (concat
       (shape-problems where x {:name [symbol? "a symbol"] :params [#(and (vector? %) (every? lvar? %)) "[?var ..]"]}
                       {:doc [string? "a string"] :where [clauses? "clauses"]
                        :cases [#(and (vector? %) (every? (fn [c] (and (map? c) (string? (:case c)) (clauses? (:where c)))) %))
                                "[{:case name :where clauses} ..]"]})
       (when (and (map? x) (= (contains? x :where) (contains? x :cases)))
         [{:problem :query-where-or-cases :at where}])))

    :lexicon/requirements
    (let [where [:requirement (:name x)]]
      (concat
       (shape-problems where x {:name [symbol? "a symbol"] :params [#(and (vector? %) (every? lvar? %)) "[?var ..]"]}
                       {:doc [string? "a string"] :holds [clauses? "clauses"] :refusal [keyword? "a keyword"]
                        :all [#(and (vector? %) (every? symbol? %)) "[requirement ..]"]})
       (when (map? x)
         (cond
           (contains? x :all)
           (concat (when (or (contains? x :holds) (contains? x :refusal))
                     [{:problem :requirement-group-holds :at where}])
                   (for [r (:all x) :when (not (get-in ctx [:requirements r]))]
                     {:problem :unknown-requirement :at where :requirement r}))
           (not (and (contains? x :holds) (contains? x :refusal)))
           [{:problem :requirement-holds-and-refusal :at where}]))))

    :lexicon/invariants
    (let [where [:invariant (:name x)]]
      (concat
       (shape-problems where x {:name [qualified-keyword? "a qualified keyword"]
                                :about [#(and (vector? %) (= 2 (count %)) (lvar? (first %))) "[?var entity]"]
                                :violation [clauses? "clauses"]}
                       {:doc [string? "a string"] :system [keyword? "a keyword"]})
       (when (and (map? x) (vector? (:about x)) (not (get-in vocab [::entities (second (:about x))])))
         [{:problem :unknown-entity :at where :entity (second (:about x))}])))

    :lexicon/actions (action-problems ctx x)

    :lexicon/consequences
    (let [where [:consequence (:name x)]]
      (concat
       (shape-problems where x {:name [qualified-keyword? "a qualified keyword"] :when [vector? "a trigger"]}
                       {:doc [string? "a string"] :where [clauses? "clauses"] :moves [map? "moves"]
                        :then [vector? "effects"] :order [int? "an integer"]})
       (when (map? x)
         (concat (trigger-problems ctx where (:when x))
                 (when (contains? x :moves) (moves-problems vocab where (:moves x)))
                 (when (contains? x :then) (effect-problems ctx where (:then x)))))))

    :lexicon/obligations
    (let [where [:obligation (:name x)]]
      (concat
       (shape-problems where x {:name [qualified-keyword? "a qualified keyword"] :actor [keyword? "an actor"]
                                :whenever [clauses? "clauses"] :owes [vector? "[[action {input}] ..]"]}
                       {:doc [string? "a string"]})
       (when (map? x)
         (concat (when (and (keyword? (:actor x)) (not (contains? actors (:actor x))))
                   [{:problem :unknown-actor :at where :actor (:actor x)}])
                 (owes-problems ctx where (:owes x))))))))

(defn- step-problems
  [{:keys [actions]} where steps]
  (if-not (vector? steps)
    [{:problem :bad-steps :at where :wants "[[action input] | [action input :refused reason] ..]"}]
    (for [[i st] (map-indexed vector steps)
          :let [[an in r reason] (when (vector? st) st)
                w (conj where i)]
          p (cond
              (not (and (vector? st) (#{2 4} (count st)) (map? in) (or (= 2 (count st)) (and (= :refused r) (keyword? reason)))))
              [{:problem :bad-step :at w :step st}]
              (not (contains? actions an)) [{:problem :unknown-action :at w :action an}]
              :else (for [k (keys in) :when (not (contains? (input-keys (get actions an)) k))]
                      {:problem :not-an-input-of :at w :action an :key k}))]
      p)))

(defn- named-twice
  [what names]
  (for [[n c] (frequencies names) :when (> c 1)] {:problem :named-twice :what what :name n}))

(defn- time-passes
  "The action a domain with a clock has without declaring it: time passes,
   moving `clock` forward `:by` so much."
  [clock]
  {:name :time/passes :by :time :input [[:by '?by [:schema :int]]] :clock clock})

(defn domain
  "The domain of `vocab`: the behaviour declared beside its entities, the
   actors acting on it and the scenarios saying what it is for, checked and
   kept as written. `decl`:

     {:behaviour [b ..]   one per entity, `{:lexicon/behaviour entity ..}`
      :actors    [a ..]   `{:lexicon/actor name :doc :sees [view ..]
                            :assumes {action {:doc :holds clauses}}}`
      :scenarios [s ..]   `{:lexicon/scenario name :doc :steps [..] :then [clauses ..]}`
      :views     {name view}  the named views (`views`) an actor may see
      :values    {name schema} named value schemas an input's `[:schema s]` may use
      :clock     attribute    the time now, a number: the domain then has the
                              action `:time/passes`, whose input `:by` moves it
                              forward, and a `[:passes ?e a]` trigger means
                              the clock passing the time `a` holds}

   A behaviour holds, each under its key and each a vector of maps:

     :lexicon/queries       {:name sym :params [?v ..] :where clauses | :cases [{:case :where}]}
     :lexicon/requirements  {:name sym :params [?v ..] :refusal kw :holds clauses}
                            | {:name sym :params [?v ..] :all [requirement ..]}, in order
     :lexicon/invariants    {:name kw :about [?v entity] :violation clauses :system kw?}
     :lexicon/actions       {:name kw :by actor-or-set :input [[key ?v domain] ..] :where clauses
                             :requires [(requirement arg ..) ..] :moves {?e {attr [from to]}}
                             :effects [effect ..] :cases [{:case :where :requires :moves :effects} ..]
                             :refusal kw}
     :lexicon/consequences  {:name kw :when trigger :where clauses :moves {..} :then [effect ..] :order n}
     :lexicon/obligations   {:name kw :actor actor :whenever clauses :owes [[action {input-key term}] ..]}

   An input's domain is `[:ref e]`, `[:maybe-ref e]`, `[:mint e]`, `[:refs e]`,
   `[:pairs e]`, `[:one-of attribute]` or `[:schema s]`, `s` in the
   vocabulary's words and the named values. An effect is `[:set ?e a v]`,
   `[:retract ?e a]`, `[:add ?e a v]`, `[:remove ?e a v]`, `[:move ?e a [from
   to]]`, `[:create ?e entity {a v ..}]`, `[:delete ?e entity]`, `[:for-each
   clauses effect ..]` or `[:when clauses effect ..]`. A trigger is
   `[:completed action {input-key term}]`, `[:becomes ?e a state-or-set]`,
   `[:created ?e entity]` or `[:passes ?e a]`. Any other key is the caller's.

   Every condition (`:where`, `:holds`, `:violation`, `:whenever`, a case's
   `:where`, a scenario's `:then`, an attribute's `:lexicon/while`) is carried
   as written and never read. Throws, with every problem found under
   `:problems`, for a word named in a structural slot that does not exist, a
   move along an undeclared edge or from a state the lifecycle lacks, a call
   to a requirement with the wrong number of arguments, a name declared
   twice, an attribute derived by a query the domain lacks, and a
   declaration not of its shape."
  [vocab {:keys [behaviour actors scenarios views values clock] :as decl}]
  (when-let [bad (seq (remove #{:behaviour :actors :scenarios :views :values :clock} (keys decl)))]
    (fail (str "a domain takes no key " (vec bad)) {:keys (vec bad)}))
  (let [registry (merge (m/default-schemas) (registry vocab) values)
        items (fn [k] (for [b behaviour, x (get b k)] x))
        by-name (fn [xs] (into {} (map (juxt :name identity)) (filter map? xs)))
        actor-names (set (keep :lexicon/actor actors))
        ctx {:vocab vocab :registry registry :actors actor-names
             :actions (cond-> (by-name (items :lexicon/actions))
                        clock (assoc :time/passes (time-passes clock)))
             :requirements (by-name (items :lexicon/requirements))
             :queries (by-name (items :lexicon/queries))}
        problems
        (vec
         (concat
          (when (and clock (not (attribute-of vocab clock)))
            [{:problem :unknown-attribute :at [:clock] :attribute clock}])
          (for [[k s] values :let [msg (domain-shapes registry s)] :when msg]
            {:problem :bad-schema :at [:values k] :schema s :message msg})
          (for [b behaviour
                p (cond
                    (not (map? b)) [{:problem :not-a-map :at [:behaviour] :value b}]
                    (not (get-in vocab [::entities (:lexicon/behaviour b)]))
                    [{:problem :unknown-entity :at [:behaviour] :entity (:lexicon/behaviour b)}]
                    :else (concat
                           (for [k (keys b) :when (and (= "lexicon" (namespace k)) (not (behaviour-keys k)))]
                             {:problem :unknown-key :at [:behaviour (:lexicon/behaviour b)] :key k})
                           (for [k (disj behaviour-keys :lexicon/behaviour :lexicon/doc)
                                 :when (and (contains? b k) (not (vector? (get b k))))]
                             {:problem :not-a-vector :at [:behaviour (:lexicon/behaviour b)] :key k})))]
            p)
          (named-twice :behaviour (keep :lexicon/behaviour (filter map? behaviour)))
          (for [k [:lexicon/queries :lexicon/requirements :lexicon/invariants :lexicon/actions
                   :lexicon/consequences :lexicon/obligations]
                p (concat (for [x (items k), p (item-problems ctx k x)] p)
                          (named-twice (keyword (name k)) (keep :name (filter map? (items k)))))]
            p)
          (for [a actors
                :let [where [:actor (:lexicon/actor a)]]
                p (concat
                   (shape-problems where a {:lexicon/actor [keyword? "a keyword"]}
                                   {:doc [string? "a string"] :sees [vector? "[view ..]"]
                                    :assumes [map? "{action {:doc :holds clauses}}"]})
                   (when (map? a)
                     (concat
                      (for [v (:sees a) :when (not (contains? views v))] {:problem :unknown-view :at where :view v})
                      (for [[an p] (:assumes a)
                            q (cond (not (contains? (:actions ctx) an)) [{:problem :unknown-action :at where :action an}]
                                    (not (and (map? p) (clauses? (:holds p)))) [{:problem :bad-assumes :at where :action an}])]
                        q))))]
            p)
          (named-twice :actor (keep :lexicon/actor (filter map? actors)))
          (for [s scenarios
                :let [where [:scenario (:lexicon/scenario s)]]
                p (concat
                   (shape-problems where s {:lexicon/scenario [string? "a string"] :steps [vector? "steps"]}
                                   {:doc [string? "a string"] :then [#(and (vector? %) (every? clauses? %)) "[clauses ..]"]})
                   (when (map? s) (step-problems ctx where (:steps s))))]
            p)
          (named-twice :scenario (keep :lexicon/scenario (filter map? scenarios)))
          (for [{:keys [order attrs]} (vals (entities vocab))
                k order
                :let [q (:derived-by (attrs k))]
                :when q
                p (let [qd (get-in ctx [:queries q])]
                    (cond (nil? qd) [{:problem :unknown-query :at [:attribute k] :query q}]
                          (not= 2 (count (:params qd)))
                          [{:problem :derived-query-arity :at [:attribute k] :query q :wants "[?self ?value]"}]))]
            p)))]
    (when (seq problems)
      (fail (str (count problems) " problem(s) in the domain: " (pr-str (first problems))) {:problems problems}))
    {::vocab vocab ::decl decl}))

(defn vocabulary-of
  "The vocabulary domain `d` was declared over."
  [d]
  (::vocab d))

(defn describe-domain
  "Domain `d` as plain data:

     {:vocabulary   (describe vocab), lifecycles and multiplicities included
      :values       {name schema}
      :clock        the clock attribute, or nil
      :docs         {entity doc}, the `:lexicon/doc` of each behaviour that has one
      :queries :requirements :invariants :actions :consequences :obligations
                    each a vector of the declarations as written, in
                    declared order, each with `:entity`, the entity whose
                    behaviour declares it
      :actors       [{:name :doc :sees :assumes} ..]
      :scenarios    [{:name :doc :steps :then} ..]
      :views        {name (describe-view v)} for every view an actor sees}"
  [d]
  (let [{:keys [behaviour actors scenarios views values clock]} (::decl d)
        items (fn [k] (vec (for [b behaviour, x (get b k)] (assoc x :entity (:lexicon/behaviour b)))))
        seen (set (mapcat :sees actors))]
    {:vocabulary (describe (::vocab d))
     :values (or values {})
     :docs (into {} (for [b behaviour :when (:lexicon/doc b)] [(:lexicon/behaviour b) (:lexicon/doc b)]))
     :queries (items :lexicon/queries)
     :requirements (items :lexicon/requirements)
     :invariants (items :lexicon/invariants)
     :actions (items :lexicon/actions)
     :consequences (items :lexicon/consequences)
     :obligations (items :lexicon/obligations)
     :clock clock
     :actors (vec (for [a actors] (-> a (dissoc :lexicon/actor) (assoc :name (:lexicon/actor a)))))
     :scenarios (vec (for [s scenarios] (-> s (dissoc :lexicon/scenario) (assoc :name (:lexicon/scenario s)))))
     :views (into {} (for [[k v] views :when (seen k)] [k (describe-view v)]))}))
