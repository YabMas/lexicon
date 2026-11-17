(ns lexicon.core
  "A domain's vocabulary, the views taken over it, and the changes a command
   may make, all as Malli schemas. Generic: nothing here names a domain, a
   table or a query. A view is data (`root-of`, `items-of`) a store reads
   in its own terms; a change is a schema whose values a store writes.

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

   A vocabulary is an immutable value built from an explicit list of entities
   and checked as a closed graph. A view is an EQL vector over it, compiled
   into a Malli map schema (see `view`). A change is the write side (see
   `change`). Plain values become view values through one Malli
   transformer (see `decoder`), whether a generated read or a hand-written
   one (see `receiver`) produced them.

   Conditions over the vocabulary are `lexicon.conditions`; who may read
   what, as conditions placed in a view, is `lexicon.guards`. A view may
   select a decision, whether a condition holds of the entity it reads
   (see `view`), which a store compiles and this namespace only carries."
  (:require
   [malli.core :as m]
   [malli.error :as me]
   [malli.transform :as mt]
   [malli.util :as mu]))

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
      (cond-> {:key k :kind :value :optional? optional? :schema s}
        (:lexicon/derived props) (assoc :derived (vec (:lexicon/derived props)))
        (:lexicon/kinds props) (assoc :kinds (:lexicon/kinds props))))))

(defn- entity
  [schema]
  (let [s (m/schema schema)]
    (when-not (= :map (m/type s))
      (fail "an entity is a :map schema; a sum-type entity is not supported yet"
            {:form (m/form s)}))
    (let [order (mapv first (m/children s))
          attrs (into {} (map (fn [[k p v]] [k (attribute k p v)])) (m/children s))
          ids (filter #(= "id" (name %)) order)
          id (first ids)]
      (when-not (and (= 1 (count ids)) (namespace id))
        (fail "an entity has exactly one qualified key named id" {:ids (vec ids)}))
      (let [ns (namespace id)
            e (keyword ns)
            strays (remove #(= ns (namespace %)) order)
            parents (filter (comp :parent? attrs) order)]
        (when (seq strays)
          (fail (str "an entity's keys are in its namespace " ns) {:entity e :keys (vec strays)}))
        (when (next parents)
          (fail (str e " has more than one parent reference") {:entity e :keys (vec parents)}))
        (doseq [k order
                d (:derived (attrs k))]
          (when-not (contains? attrs d)
            (fail (str k " is derived from " d ", which is no attribute of " e) {:key k :from d})))
        {:name e :id id :schema s :attrs attrs :order order}))))

(defn- relation-target
  [{:keys [join]}]
  (keyword (namespace join)))

(defn vocabulary
  "The vocabulary of the entity schemas `schemas`. Throws for an entity named
   twice, a reference to an entity not among them, a relation whose join is
   not a reference back to the entity declaring it, or two relations joining
   on the same reference."
  [schemas]
  (let [index (reduce (fn [acc e]
                        (when (acc (:name e))
                          (fail (str "entity " (:name e) " is declared twice") {:entity (:name e)}))
                        (assoc acc (:name e) e))
                      {}
                      (map entity schemas))]
    (doseq [{e :name attrs :attrs} (vals index)
            a (vals attrs)]
      (case (:kind a)
        :reference
        (when-not (index (:to a))
          (fail (str (:key a) " refers to " (:to a) ", which is not in the vocabulary")
                {:key (:key a) :to (:to a)}))

        :relation
        (let [j (get-in index [(relation-target a) :attrs (:join a)])]
          (when-not (and (= :reference (:kind j)) (= e (:to j)))
            (fail (str "relation " (:key a) " joins on " (:join a) ", which is no reference to " e)
                  {:key (:key a) :join (:join a)})))

        nil))
    (doseq [[join ks] (group-by :join (for [{:keys [attrs]} (vals index)
                                            a (vals attrs)
                                            :when (= :relation (:kind a))]
                                        a))
            :when (next ks)]
      (fail (str "relations " (mapv :key ks) " both join on " join) {:join join :keys (mapv :key ks)}))
    {::entities index}))

(defn entities
  "Entity name -> `{:name :id :schema :attrs :order}` for every entity of
   `vocab`; `:order` is its keys as declared."
  [vocab]
  (::entities vocab))

(defn entity-named
  "The entity of `vocab` named `e`; throws for none."
  [vocab e]
  (or (get-in vocab [::entities e])
      (fail (str "no entity " e " in the vocabulary") {:entity e})))

(defn attribute-of
  "The description of attribute `k` in `vocab`, or nil."
  [vocab k]
  (when (qualified-keyword? k)
    (get-in vocab [::entities (keyword (namespace k)) :attrs k])))

(defn reach
  "The one to-one reference of entity `from` that reaches attribute `k` of
   another entity. Throws when none does or more than one does: a second
   reference to the same entity is reached by nesting it instead."
  [vocab from k]
  (let [target (keyword (namespace k))
        {:keys [attrs order]} (entity-named vocab from)
        refs (filter #(and (= :reference (:kind %)) (= target (:to %)))
                     (map attrs order))]
    (case (count refs)
      1 (first refs)
      0 (fail (str from " reaches no " k) {:entity from :key k})
      (fail (str from " reaches " k " through " (mapv :key refs) "; nest the one meant")
            {:entity from :key k :through (mapv :key refs)}))))

(defn graph
  "The whole vocabulary as one value.

   `:entities` maps each entity name to its `:parent`, the entity its parent
   reference names or nil for a root, and, where it has any, `:kinds`: value
   key -> the map its `:lexicon/kinds` gives.

   `:edges` has one edge per reference: `{:entity e :key k :refers-to t
   :parent? bool}`. Where a relation of `t` joins on it, the edge carries
   `:relation {:name :min :max}`, the relation's key and cardinality: the
   edge walked from `t` back to `e`."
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

;; -----------------------------------------------------------------------------
;; Views
;; -----------------------------------------------------------------------------

(defn view?
  "Whether `x` is a view."
  [x]
  (and (m/schema? x) (contains? (m/properties x) ::root)))

(defn root-of
  "The entity view `v` is rooted at."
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
     :holds a decision: `:criteria`, read as whether they hold"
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
   `root` or, by default, at the entity of the first key it names.

     :group/name                       an attribute of the root, required
     [:group/name {:optional true}]    the same, optional
     :organization/name                another entity's attribute, reached
                                       through the root's one reference to it;
                                       nil when that reference is nullable
     {:group/organization [..]}        a to-one reference, nested
     {:group/members [..]}             a relation, as a vector of nested views,
                                       bounded by its cardinality unless
                                       :where or :limit narrow it
     {'(:group/members {:order-by [..]}) [..]}
                                       the same, with EQL parameters: :where
                                       and :order-by over the child's
                                       attributes, :limit children per parent
     '(::k {:holds c})                 a decision: whether criteria `c` (see
                                       `lexicon.conditions/normalize`) hold of the
                                       root, under a key that is no attribute;
                                       a store compiles `c`, this carries it
     another view of the same root     its keys, spliced in

   A later element replaces an earlier one for the same key. Throws, here, for
   anything the vocabulary does not reach."
  ([vocab selection]
   (view vocab selection (some-> (first-key (first selection)) namespace keyword)))
  ([vocab selection root]
   (entity-named vocab root)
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

;; -----------------------------------------------------------------------------
;; Changes
;; -----------------------------------------------------------------------------

(defn change-of
  "The entity change `c` is a change to; nil for a schema that is no change."
  [c]
  (when (m/schema? c) (::change-of (m/properties c))))

(defn change
  "The change a command may make to one entity: the stored attributes `ks`,
   each optional, no other key admitted. It is the command's input schema and
   what a store encodes (see `encoder`) into what a write sets. Throws for
   a key that is derived, a relation, or another entity's."
  [vocab ks]
  (when (empty? ks)
    (fail "a change names at least one attribute" {}))
  (let [root (keyword (namespace (first ks)))]
    (m/schema
     (into [:map {:closed true ::change-of root}]
           (map (fn [k]
                  (let [a (attribute-of vocab k)]
                    (when (or (nil? a) (not= root (keyword (namespace k)))
                              (= :relation (:kind a)) (:derived a) (= "id" (name k)))
                      (fail (str k " is not a stored attribute of " root) {:entity root :key k}))
                    [k {:optional true} (:schema a)])))
           ks))))

;; -----------------------------------------------------------------------------
;; Values: plain data <-> view, one Malli transformer
;; -----------------------------------------------------------------------------

(defn- ->keyword
  [x]
  (if (and (string? x) (seq x)) (keyword x) x))

(defn- keyword->text
  "A keyword's full name, namespace included, so it reads back as itself."
  [x]
  (if (keyword? x) (subs (str x) 1) x))

(defn- keyword-enum?
  [schema]
  (every? keyword? (m/children schema)))

(def transformer
  "Plain values <-> view values, by type, for what plain data cannot carry:
   text <-> a keyword `:enum` or `:keyword`. A value it has no rule for
   passes unchanged, so validation, not decoding, refuses it. How a store
   represents a value, a timestamp as json text say, is the store's to undo
   before a value reaches this. A codec (see `decoder`) replaces it at its
   attribute, so one that decodes a store's representation composes it
   after its own (`mt/transformer`), to keep these rules there too."
  (mt/transformer
   {:name :lexicon
    :decoders {:keyword ->keyword
               :enum {:compile (fn [schema _]
                                 (when (keyword-enum? schema) ->keyword))}}
    :encoders {:keyword keyword->text
               :enum {:compile (fn [schema _]
                                 (when (keyword-enum? schema) keyword->text))}}}))

(defn- with-property
  "`s` with property `k` set to `f` guarded against nil, on the schema inside
   a `:maybe`: Malli runs an inner decoder on nil too, and a codec never sees
   it."
  [s k f]
  (if (= :maybe (m/type s))
    (m/into-schema :maybe (m/properties s) [(with-property (first (m/children s)) k f)] (m/options s))
    (mu/update-properties s assoc k #(if (nil? %) % (f %)))))

(defn- with-codecs
  "`schema` with `(codec k)`, where non-nil, as the `:<direction>/lexicon`
   property of every entry `k`, at every depth. The copy is what the
   transformer runs over; `schema` itself is never changed."
  [schema direction codec]
  (let [prop (keyword (name direction) "lexicon")]
    (m/walk schema
            (m/schema-walker
             (fn [s]
               (if (= :map (m/type s))
                 (mu/transform-entries
                  s
                  (partial mapv (fn [[k p v :as entry]]
                                  (if-let [f (when (qualified-keyword? k) (codec k))]
                                    [k p (with-property v prop f)]
                                    entry))))
                 s))))))

(defn decoder
  "A function from a plain value of view `view`, keyed by attribute, to the
   view's value: decoded by type at every depth and checked. `codec`, from
   attribute to a Malli decoder function or nil, overrides the type's rule
   for what the type cannot say. Throws ex-info naming the root and the
   humanized explanation for one that does not check; Malli's default
   messages carry no value, so neither does this unless a schema's own
   `:error/fn` interpolates one."
  ([view] (decoder view (constantly nil)))
  ([view codec]
   (let [decode (m/decoder (with-codecs view :decode codec) transformer)
         valid? (m/validator view)
         root (root-of view)]
     (fn [x]
       (let [value (decode x)]
         (if (valid? value)
           value
           (let [explain (me/humanize (m/explain view value))]
             (throw (ex-info (str "a " (some-> root name) " read is not the value its view promises: "
                                  (pr-str explain))
                             {:entity root :explain explain})))))))))

(defn encoder
  "A function from a value of change `c` to its plain value, still keyed by
   attribute: checked, then encoded by type with `codec` overriding as in
   `decoder`. Throws ex-info naming the keys for a value that is not one of
   `c`; a key the change does not admit is named too."
  ([c] (encoder c (constantly nil)))
  ([c codec]
   (let [encode (m/encoder (with-codecs c :encode codec) transformer)
         valid? (m/validator c)]
     (fn [value]
       (when-not (valid? value)
         (let [explain (me/humanize (m/explain c value))]
           (throw (ex-info (str "not a " (some-> (change-of c) name) " change: " (pr-str explain))
                           {:entity (change-of c) :explain explain}))))
       (encode value)))))

(defn receiver
  "A function from a row a hand-written read returns to a value of view
   `view`, the same value a generated read of it gives. `:keys` maps a row key
   to the attribute it holds; a row key that already is one passes as it is.
   Keys the view does not select are dropped, so a wide row is not an error;
   a missing one is. Renaming is top-level: a nested value must already be
   keyed by attribute. Decodes and checks as `decoder`."
  ([view] (receiver view {}))
  ([view {:keys [keys codec] :or {codec (constantly nil)}}]
   (let [selected (set (map first (m/children view)))
         decode (decoder view codec)]
     (fn [row]
       (decode (into {}
                     (keep (fn [[k v]]
                             (let [a (get keys k k)]
                               (when (selected a) [a v]))))
                     row))))))
