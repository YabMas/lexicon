(ns lexicon.install
  "The one place Lexicon touches a global: it makes a vocabulary's words
   resolvable wherever Malli resolves a schema, so a function's signature
   can be written in them where the function is defined.

   Malli builds a function's schema when the function is defined, and a word
   in it (`:shelf/id`, `:desk/shelf-label`) is looked up in Malli's default
   registry at that moment. So the vocabulary is installed once, where it is
   declared, and each namespace declaring views installs them before its
   first function:

     (def vocabulary (install/vocabulary! (lexicon/vocabulary [Shelf Book])))

     (install/views! (lexicon/views vocabulary {:desk/shelf-label [:shelf/id :shelf/label]}))

   `lexicon.core` declares and never installs; nothing there requires this
   namespace, and a program passing registries explicitly never needs it.
   This still evaluates nothing: it reads no value and decides no condition."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]
   [malli.registry :as mr]))

(defonce ^:private words (atom nil))

;; shape name -> the name of the vocabulary that installed it
(defonce ^:private owners (atom {}))

(defn- namespaces
  [named]
  (into #{} (map (comp keyword namespace key)) named))

(defn vocabulary!
  "Install `vocab`: Malli's default registry becomes Malli's own schemas and
   the attributes of `vocab`, each under its key. Returns `vocab`. Installing
   again (a reload) keeps the views already installed.

   Several vocabularies may be installed, each where it is declared; a
   vocabulary's `:uses` are not installed for it. A name has one owner in a
   process: throws for a shape another vocabulary, by its name, already
   installed, and for one named as the namespace of an installed view."
  [vocab]
  (let [n      (lexicon/name-of vocab)
        shapes (concat (keys (lexicon/entities vocab)) (keys (lexicon/value-shapes vocab)))]
    (doseq [s shapes]
      (when (and (contains? @owners s) (not= n (@owners s)))
        (throw (ex-info (str s " belongs to vocabulary " (@owners s) "; vocabulary " n
                             " declares it too, and a name has one owner")
                        {:shape s :owner (@owners s) :vocabulary n})))
      (when (some #(and (lexicon/view? (val %)) (= s (keyword (namespace (key %))))) @words)
        (throw (ex-info (str s " is the namespace of an installed view; a shape cannot take it")
                        {:shape s :vocabulary n}))))
    (when (nil? @words)
      (mr/set-default-registry! (mr/mutable-registry words)))
    (swap! owners into (map (fn [s] [s n])) shapes)
    (swap! words #(merge (m/default-schemas) % (lexicon/registry vocab)))
    vocab))

(defn views!
  "Install the named views `named`, a map as `lexicon/views` gives. Returns
   it. Throws before a vocabulary is installed, for a name that is no
   view's, and for a view named in the namespace of a shape any installed
   vocabulary declares: the words are the vocabularies' and their views',
   nothing else."
  [named]
  (when (nil? @words)
    (throw (ex-info "no vocabulary is installed; call vocabulary! where it is declared" {})))
  (doseq [[k v] named]
    (when-not (and (qualified-keyword? k) (lexicon/view? v))
      (throw (ex-info (str k " is not a named view") {:view k}))))
  (doseq [n (namespaces named)]
    (when (contains? @owners n)
      (throw (ex-info (str "a view is named in the namespace of " n ", a shape of vocabulary "
                           (@owners n))
                      {:shape n :owner (@owners n)}))))
  (swap! words merge named)
  named)

(defn view
  "The installed view named `k`; throws for none."
  [k]
  (let [v (get @words k)]
    (when-not (lexicon/view? v)
      (throw (ex-info (str "no view " k " is installed") {:view k})))
    v))
