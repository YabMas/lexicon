(ns lexicon.layering-test
  "What the library is made of, read from source and never by loading it:
   `lexicon.core`, which requires nothing but `malli.core`, and
   `lexicon.install`, the one place a global is touched, which nothing in
   the core requires. Lexicon declares and never evaluates, so nothing here
   may grow another namespace or require without this test, and the
   decision behind it, changing."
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
  (testing "the library is the core and the installing"
    (is (= #{"core.clj" "install.clj"}
           (set (map #(.getName %) (.listFiles (java.io.File. "src/lexicon")))))))
  (testing "which requires only malli.core"
    (is (= '#{malli.core} (requires "src/lexicon/core.clj"))))
  (testing "and installing requires the core and Malli, never the reverse"
    (is (= '#{lexicon.core malli.core malli.registry} (requires "src/lexicon/install.clj"))))
  (testing "nothing of the library requires verdict, which evaluates what it declares"
    (is (= [] (for [f (.listFiles (java.io.File. "src/lexicon"))
                    n (requires (.getPath f))
                    :when (.startsWith (str n) "verdict")]
                [(.getName f) n])))))
