(ns verdict.test-check
  "Verdict under test.check, so a spec runs where a `defspec` does. test.check
   supplies only the seed of each case; drawing, checking and shrinking are
   verdict's own, at the level of operations, so the seed is never shrunk.

     (defspec orders-keep-their-word 200 (vt/property spec))

   A failing case throws an ex-info whose data holds `:verdict/failure` and
   `:verdict/shrunk`, the shrunk trace; `failure` reads it back from what
   `quick-check` returns."
  (:require
   [clojure.test.check.generators :as tgen]
   [clojure.test.check.properties :as prop]
   [verdict.check :as check]
   [verdict.generate :as gen]))

(defn property
  "A test.check property: one generated case of `s` per trial, failing on the
   first check a step fails. `opts` are `verdict.check/run-case`'s."
  ([s] (property s {}))
  ([s opts]
   (let [s (check/spec s)]
     (prop/for-all [seed (tgen/no-shrink tgen/large-integer)]
       (let [{:keys [failures]} (check/run-case s (gen/engine seed) opts)]
         (if-let [{:keys [failure trace]} (first failures)]
           (let [shrunk (check/shrink s trace (check/signature failure))]
             (throw (ex-info (str "verdict: " (pr-str (check/signature failure)))
                             {:verdict/failure failure :verdict/shrunk shrunk})))
           true))))))

(defn failure
  "The `{:verdict/failure :verdict/shrunk}` of a failed `quick-check` result
   `r`, or nil when it passed. A host may wrap the exception the property
   threw, so its causes are read too."
  [r]
  (loop [e (:result r)]
    (when (some? e)
      (if (contains? (ex-data e) :verdict/failure)
        (select-keys (ex-data e) [:verdict/failure :verdict/shrunk])
        (recur (ex-cause e))))))
