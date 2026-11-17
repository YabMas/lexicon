(ns lexicon.codecs
  "Plain values <-> the values of a view (`lexicon.core/view`) and of a
   change (`lexicon.changes/change`), through one Malli transformer.
   Store-facing: what a store reads becomes a view's value through
   `decoder`, whether a generated read or a hand-written one (`receiver`)
   produced it, and a change's value becomes what a store writes through
   `encoder`. A project with no store never loads this."
  (:require
   [lexicon.changes :as changes]
   [lexicon.core :as lexicon]
   [malli.core :as m]
   [malli.error :as me]
   [malli.transform :as mt]
   [malli.util :as mu]))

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
         root (lexicon/root-of view)]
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
           (throw (ex-info (str "not a " (some-> (changes/change-of c) name) " change: " (pr-str explain))
                           {:entity (changes/change-of c) :explain explain}))))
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
