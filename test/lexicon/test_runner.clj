(ns lexicon.test-runner
  "Runs every test namespace under `test/`, on JVM Clojure and babashka
   alike, and exits non-zero when one fails."
  (:require
   [clojure.test :as t]))

(def namespaces
  '[lexicon.layering-test
    lexicon.core-test
    lexicon.value-shapes-test
    lexicon.changes-test
    lexicon.codecs-test
    lexicon.conditions-test
    lexicon.guards-test])

(defn -main
  [& _]
  (apply require namespaces)
  (let [{:keys [fail error]} (apply t/run-tests namespaces)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
