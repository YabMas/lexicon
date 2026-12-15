(ns verdict.test-runner
  "Runs every verdict test namespace, on JVM Clojure and babashka alike, and
   exits non-zero when one fails."
  (:require
   [clojure.test :as t]))

(def namespaces
  '[verdict.query-test
    verdict.model-test
    verdict.check-test
    verdict.render-test])

(defn -main
  [& _]
  (apply require namespaces)
  (let [{:keys [fail error]} (apply t/run-tests namespaces)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
