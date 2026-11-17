(ns lexicon.layering-test
  "The dependency direction between Lexicon's namespaces, read from their
   `ns` forms and never by loading them: the core requires nothing of the
   store-facing layer, and every namespace requires only Malli beyond the
   library itself."
  (:require
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is testing]]))

(defn- requires
  "The namespaces the `ns` form of source file `path` requires."
  [path]
  (let [[_ns _name & clauses] (edn/read-string (slurp path))]
    (set (for [clause clauses
               :when (and (seq? clause) (= :require (first clause)))
               spec (rest clause)]
           (if (vector? spec) (first spec) spec)))))

(def ^:private allowed
  "Namespace -> every namespace it may require. The core is the first
   entry; the rest are store-facing."
  '{lexicon.core #{malli.core}
    lexicon.changes #{lexicon.core malli.core}
    lexicon.codecs #{lexicon.core lexicon.changes malli.core malli.error malli.transform malli.util}
    lexicon.conditions #{lexicon.core malli.core}
    lexicon.guards #{lexicon.core lexicon.conditions malli.core}})

(deftest layering-test
  (doseq [[n may] allowed
          :let [path (str "src/lexicon/" (name (symbol (subs (str n) (count "lexicon.")))) ".clj")
                found (requires path)]]
    (testing (str n " requires only what its layer allows")
      (is (= #{} (set (remove may found))))))
  (testing "the core requires nothing of the library but itself"
    (is (= '#{malli.core} (requires "src/lexicon/core.clj"))))
  (testing "every source namespace is accounted for"
    (is (= (set (map #(str (subs (str %) (count "lexicon.")) ".clj") (keys allowed)))
           (set (map #(.getName %) (.listFiles (java.io.File. "src/lexicon"))))))))
