(ns lexicon.layering-test
  "What the library is made of, read from source and never by loading it:
   one namespace, which requires nothing but `malli.core`. Lexicon declares
   and never evaluates, so nothing here may grow a second namespace or a
   second require without this test, and the decision behind it, changing."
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

(deftest layering-test
  (testing "the library is one namespace"
    (is (= #{"core.clj"}
           (set (map #(.getName %) (.listFiles (java.io.File. "src/lexicon")))))))
  (testing "which requires only malli.core"
    (is (= '#{malli.core} (requires "src/lexicon/core.clj")))))
