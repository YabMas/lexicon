(ns lexicon.changes
  "The write side of a vocabulary (`lexicon.core`): the change a command may
   make to one entity, as a Malli schema. Store-facing: a project that
   writes to no store never loads this. A change is specified and checked
   here and encoded by `lexicon.codecs/encoder`; it is never performed. The
   caller's own named write applies it."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]))

(defn- fail
  [msg data]
  (throw (ex-info msg data)))

(defn change-of
  "The entity change `c` is a change to; nil for a schema that is no change."
  [c]
  (when (m/schema? c) (::change-of (m/properties c))))

(defn change
  "The change a command may make to one entity: the stored attributes `ks`,
   each optional, no other key admitted. It is the command's input schema and
   what a store encodes (see `lexicon.codecs/encoder`) into what a write
   sets. Throws for a key that is derived, a relation, or another entity's,
   and for the keys of a value shape."
  [vocab ks]
  (when (empty? ks)
    (fail "a change names at least one attribute" {}))
  (let [root (keyword (namespace (first ks)))]
    (when (contains? (lexicon/value-shapes vocab) root)
      (fail (str root " is a value shape; a change is to an entity, which a store can find again by its id")
            {:entity root}))
    (m/schema
     (into [:map {:closed true ::change-of root}]
           (map (fn [k]
                  (let [a (lexicon/attribute-of vocab k)]
                    (when (or (nil? a) (not= root (keyword (namespace k)))
                              (= :relation (:kind a)) (:derived a) (= "id" (name k)))
                      (fail (str k " is not a stored attribute of " root) {:entity root :key k}))
                    [k {:optional true} (:schema a)])))
           ks))))
