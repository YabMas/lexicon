(ns verdict.query-test
  "The Datalog subset conditions are written in: patterns over the world,
   functions and predicates, negation, disjunction and rules."
  (:require
   [clojure.test :refer [deftest is]]
   [verdict.query :as q]))

(def world
  {:order {1 {:order/id 1 :order/status :open :order/tags #{:gift :rush} :order/note {:note/text "hi"}}
           2 {:order/id 2 :order/status :paid}}
   :line {10 {:line/id 10 :line/order 1 :line/qty 2}
          11 {:line/id 11 :line/order 1 :line/qty 5}
          12 {:line/id 12 :line/order 2 :line/qty 1}}})

(def rules '[[(big ?l) [?l :line/qty ?q] [(> ?q 3)]]
             [(open-or-big ?o) [?o :order/status :open]]
             [(open-or-big ?o) [?l :line/order ?o] (big ?l)]])

(def c (q/context world rules))
(defn- ids [v cls] (set (map #(get % v) (q/q c cls))))

(deftest patterns
  (is (= #{1} (ids '?o '[[?o :order/status :open]])))
  (is (= #{:gift :rush} (ids '?t '[[1 :order/tags ?t]])) "a collection is a fact per element")
  (is (= #{"hi"} (ids '?t '[[1 :order/note ?n] [(get ?n :note/text) ?t]])) "a value is read whole")
  (is (= #{10 11} (ids '?l '[[?l :line/order 1]])))
  (is (= #{} (ids '?o '[[?o :order/missing _]])) "nil is no fact"))

(deftest functions-and-predicates
  (is (= #{11} (ids '?l '[[?l :line/qty ?q] [(> ?q 3)]])))
  (is (= #{6} (ids '?n '[[11 :line/qty ?q] [(inc ?q) ?n]])))
  (is (= #{2} (ids '?o '[[?o :order/id _] [(missing? ?o :order/tags)]])))
  (is (= #{:gift :rush} (ids '?t '[[(identity #{:gift :rush}) [?t ...]]])) "a collection binding")
  (is (thrown? Exception (doall (q/q c '[[(> ?q 3)]]))) "an unbound argument is an error, never false")
  (is (= #{[10 11] [10 12] [11 12]}
         (set (map (juxt '?a '?b) (q/q c '[[?a :line/id _] [?b :line/id _] [(compare ?a ?b) ?n] [(< ?n 0)]]))))
      "compare orders two values of one kind, so distinct entities are counted by a chain")
  (is (= #{} (ids '?n '[[(compare 1 "a") ?n]])) "values of different kinds have no order"))

(deftest negation-disjunction-and-rules
  (is (= #{2} (ids '?o '[[?o :order/id _] (not [?o :order/status :open])])))
  (is (= #{2} (ids '?o '[[?o :order/id _] (not-join [?o] [?l :line/order ?o] (big ?l))])))
  (is (= #{1 2} (ids '?o '[(or [?o :order/status :open] [?o :order/status :paid])])))
  (is (= #{1} (ids '?o '[(open-or-big ?o)])))
  (is (= #{11} (ids '?l '[(big ?l)])))
  (is (= [{:problem :recursive-rule :rule 'r}] (q/rule-problems (q/compile-rules '[[(r ?x) (r ?x)]]) [])))
  (is (= :undefined-rule (:problem (first (q/rule-problems (q/compile-rules rules) ['[(huge ?l)]]))))))

(deftest read-without-running
  (is (= #{:line/qty :order/status} (q/attributes '[[?l :line/qty ?q] (not [?o :order/status :open])] {})))
  (is (= '[[?h :hold/status :waiting]] (q/rename-self '[[?self :hold/status :waiting]] '?h))))
