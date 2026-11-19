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

     :lexicon/ref e         an id of entity `e`: a to-one reference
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
                            never stored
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
   condition is well-formed or means anything; whoever evaluates it does."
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

(defn- attribute
  [k props v]
  (let [s (m/schema v)
        optional? (boolean (:optional props))]
    (cond
      (:lexicon/many props)
      (do (when-not optional?
            (fail (str "relation " k " is not an optional key") {:key k}))
          (merge {:key k :kind :relation :join (:lexicon/many props) :schema s}
                 (cardinality k s)))

      (:lexicon/ref props)
      {:key k :kind :reference :to (:lexicon/ref props)
       :parent? (boolean (:lexicon/parent props))
       :nullable? (= :maybe (m/type s)) :optional? optional? :schema s}

      :else
      (let [embeds (vec (distinct (map (comp :name shape) (embedded s))))]
        (cond-> {:key k :kind :value :optional? optional? :schema s}
          (:lexicon/derived props) (assoc :derived (vec (:lexicon/derived props)))
          (:lexicon/kinds props) (assoc :kinds (:lexicon/kinds props))
          (seq embeds) (assoc :embeds embeds))))))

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
         :reference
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
   :refers-to t :parent? bool}`. Where a relation of `t` joins on it, the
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
                       :when (= :reference (:kind a))]
                   (cond-> {:entity name :key k :refers-to (:to a) :parent? (:parent? a)}
                     (relations k) (assoc :relation (relations k)))))}))

(defn- attribute-data
  [a]
  (let [form (m/form (:schema a))]
    (case (:kind a)
      :reference {:key (:key a) :kind :ref :to (:to a) :parent? (:parent? a)
                  :nullable? (:nullable? a) :optional? (:optional? a) :schema form}
      :relation {:key (:key a) :kind :many :to (relation-target a) :join (:join a)
                 :min (:min a) :max (:max a) :schema form}
      :value (cond-> {:key (:key a) :kind (if (:derived a) :derived :stored)
                      :optional? (:optional? a) :schema form}
               (:derived a) (assoc :from (:derived a))
               (:kinds a) (assoc :kinds (:kinds a))
               (:embeds a) (assoc :embeds (:embeds a))))))

(defn describe
  "The whole vocabulary as plain data, for a tool that draws it or checks
   code against it: nothing in it is a schema object, and it prints and
   reads back as EDN wherever the declared schemas' own forms do.

     {:entities {e {:id k :parent e'-or-nil :attributes [a ..]}}
      :values   {v {:attributes [a ..]}}}

   `:attributes` are in declared order, each `{:key k :kind kind :schema
   form}` and, by kind:

     :stored   a value held: `:optional?`; `:kinds` where it names one of a
               fixed set; `:embeds`, the value shapes its schema nests
     :derived  a value computed: `:from`, the attributes it is computed
               from; `:optional?`, and `:kinds`, `:embeds` as a stored one
     :ref      a to-one reference: `:to` the entity, `:parent?`,
               `:nullable?`, `:optional?`
     :many     a relation: `:to` the entity, `:join` its reference back,
               `:min` and `:max` (nil for none)"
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
                        (:one :many) (let [inner (nested-view s)]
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
