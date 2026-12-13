(ns verdict.check-test
  "The four checks, each shown firing on a defect planted in the toy shop,
   the failing trace shrunk to its minimum, and a clean shop passing with
   every declaration reached."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.test.check :as tc]
   [verdict.check :as check]
   [verdict.coverage :as cov]
   [verdict.generate]
   [verdict.operation :as op]
   [verdict.test-check :as vt]
   [verdict.toy :as toy]))

(deftest the-declarations-are-well-formed
  (is (= [] (op/problems toy/vocab toy/operations toy/invariants))))

(deftest a-broken-declaration-is-named
  (let [broken [(-> (first toy/operations)
                    (assoc :operation/on :open-order/city)
                    (assoc :operation/requires [:= :order/status :open])
                    (dissoc :operation/enacts))]]
    (is (= #{{:problem :enacts-nothing :operation :order/open}
             {:problem :on-is-no-input-reference :on :open-order/city :operation :order/open}
             {:problem :not-here :key :order/status :at :open-order :in :operation/requires :operation :order/open}}
           (set (op/problems toy/vocab broken [])))))
  (is (= [{:problem :invariant-on-a-value-shape :on :address :invariant :address/nonsense}]
         (op/problems toy/vocab [] [{:invariant/name :address/nonsense :invariant/on :address}]))))

(deftest a-faithful-system-passes
  (let [{:keys [failures coverage]} (check/run (toy/spec) {:cases 60 :seed 7})]
    (is (= [] failures))
    (testing "and the run reached every declaration (a fixed-seed coverage floor)"
      (is (= {:never-admitted [] :never-refused []
              :invariants-never-checked [] :values-never-seen {}}
             (cov/missing coverage toy/vocab toy/operations toy/invariants))))))

(deftest values-are-counted-wherever-the-entity-is-declared
  (testing "an entity of a vocabulary the operations' vocabulary uses"
    (is (= {:order/status #{:open :placed :shipped :delivered :cancelled}
            :line/status #{:live :void}}
           (:values-never-seen (cov/missing {} toy/vocab [] [])))))
  (testing "an entity the vocabulary declares itself"
    (is (= {:order/status #{:open :placed :shipped :delivered :cancelled}
            :line/status #{:live :void}}
           (:values-never-seen (cov/missing {} toy/shop [] []))))))

(deftest a-case-says-where-it-ended
  (let [s (toy/spec)
        {:keys [observed] :as r}
        (check/run s {:cases 20 :seed 3
                      :observe {:init {:steps 0 :admitted 0 :ops #{}}
                                :step (fn [acc {:keys [admitted? op]}]
                                        (cond-> (update acc :steps inc)
                                          admitted? (-> (update :admitted inc) (update :ops conj op))))}})]
    (testing "the fold runs once per step of every case, in case order"
      (is (= 20 (count observed)))
      (is (every? #(<= (:admitted %) (:steps %)) observed))
      (is (some #(seq (:ops %)) observed)))
    (testing "a case's final state is the state its trace replays to"
      (let [c (check/run-case s (verdict.generate/engine 3) {})]
        (is (= (:state (check/replay s (:trace c))) (:state c)))
        (is (= ((:project (:adapter s)) (:state c)) (:world c)))))
    (testing "without :observe nothing is folded"
      (is (not (contains? (check/run s {:cases 2 :seed 3}) :observed))))
    (is (= [] (:failures r)))))

(deftest a-weight-shifts-what-a-run-looks-at
  (let [looked (fn [s] (let [ops (:operations (:coverage (check/run s {:cases 40 :seed 5 :guided? false})))
                             {:keys [admitted refused]} (get ops :order/cancel)]
                         (+ (or admitted 0) (or refused 0))))
        plain (looked (toy/spec))
        heavy (looked (assoc (toy/spec) :weights {:order/cancel 8}))]
    (is (> heavy (* 3 plain)) (str "cancel looked at " plain " times plain, " heavy " weighted"))
    (testing "and a weighted run still reaches every declaration"
      (is (= {:never-admitted [] :never-refused []
              :invariants-never-checked [] :values-never-seen {}}
             (cov/missing (:coverage (check/run (assoc (toy/spec) :weights {:order/cancel 3})
                                                {:cases 60 :seed 7}))
                          toy/vocab toy/operations toy/invariants)))))
  (testing "a weight is checked against the operations"
    (is (= [{:problem :weight-of-no-operation :operation :order/nope}
            {:problem :weight-not-positive :operation :order/ship :weight 0}]
           (op/weight-problems toy/operations {:order/nope 2 :order/ship 0})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (check/spec (assoc (toy/spec) :weights {:order/ship 1.5}))))))

(def caught
  "Each planted defect, the check that catches it, and the smallest trace
   showing it."
  {:ship-unplaced {:kind :agreement :op :order/ship :dir :admitted-without-requires
                   :shrunk [:order/open :order/ship]}
   :place-needs-two {:kind :agreement :op :order/place :dir :refused-under-requires
                     :shrunk [:order/open :line/add :order/place]}
   :bump-twice {:kind :effect :op :line/bump
                :shrunk [:order/open :line/add :line/bump]}
   :ship-voids-lines {:kind :invariant :invariant :order/placed-has-a-live-line
                      :shrunk [:order/open :line/add :order/place :order/ship]}
   :system-misreads {:kind :system-disagrees :system [:too-many-lines]
                     :shrunk [:order/open :line/add :line/add :line/add]}
   :sloppy-state {:kind :inconsistent :op :order/cancel
                  :shrunk [:order/open :order/cancel]}})

(deftest every-check-catches-its-defect
  (doseq [[mutant {:keys [shrunk] :as expected}] caught]
    (testing (str mutant)
      (let [{:keys [failures]} (check/run (toy/spec #{mutant}) {:cases 60 :seed 7})
            f (first failures)]
        (is (= 1 (count failures)))
        (is (= (dissoc expected :shrunk) (check/signature (:failure f))))
        (is (= shrunk (mapv :op (:shrunk f))) "shrunk to the smallest trace")))))

(deftest a-shrunk-trace-replays-as-data
  (let [{:keys [failures]} (check/run (toy/spec #{:bump-twice}) {:cases 20 :seed 3})
        trace (:shrunk (first failures))]
    (is (= [{:op :order/open :input {:open-order/order 1 :open-order/city "Ghent"}}
            {:op :line/add :input {:add-line/line 1 :add-line/order 1 :add-line/quantity 1}}
            {:op :line/bump :input {:bump/line 1}}]
           trace))
    (is (= :effect (:kind (:failure (check/replay (toy/spec #{:bump-twice}) trace)))))))

(deftest an-actor-s-promise-is-never-broken
  (let [s (check/spec (toy/spec))
        trace [{:op :order/open :input {:open-order/order 1 :open-order/city "Lyon"}}
               {:op :order/delivered :input {:delivered/order 1}}]]
    (testing "a carrier reporting an order that was never shipped is no trace at all"
      (is (= {:invalid (second trace)} (check/replay s trace))))
    (testing "and generation never draws one"
      (let [{:keys [failures]} (check/run s {:cases 60 :seed 11})]
        (is (= [] failures))))))

(deftest under-test-check
  (is (:pass? (tc/quick-check 30 (vt/property (toy/spec)) :seed 5)))
  (let [r (tc/quick-check 30 (vt/property (toy/spec #{:bump-twice})) :seed 5)]
    (is (not (:pass? r)))
    (is (= {:kind :effect :op :line/bump} (check/signature (:verdict/failure (vt/failure r)))))
    (is (= [:order/open :line/add :line/bump] (mapv :op (:verdict/shrunk (vt/failure r)))))))
