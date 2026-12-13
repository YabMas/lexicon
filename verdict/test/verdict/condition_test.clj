(ns verdict.condition-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [verdict.condition :as c]
   [verdict.toy :as toy]))

(def world
  {:order {1 {:order/id 1 :order/status :open :order/address {:address/city "Ghent"} :order/shipped-to nil}
           2 {:order/id 2 :order/status :placed :order/address {:address/city "Lyon"} :order/shipped-to nil}}
   :line {10 {:line/id 10 :line/order 1 :line/quantity 2 :line/status :live}
          11 {:line/id 11 :line/order 1 :line/quantity 4 :line/status :void}
          12 {:line/id 12 :line/order 2 :line/quantity 1 :line/status :live}}})

(defn- holds?
  ([focus value c] (holds? focus value c {}))
  ([focus value c ctx]
   (c/holds? (merge {:vocab toy/vocab :world world} ctx) focus value c)))

(def o1 (get-in world [:order 1]))
(def l10 (get-in world [:line 10]))

(deftest the-base-language
  (testing "comparisons and junctions"
    (is (holds? :order o1 [:= :order/status :open]))
    (is (holds? :order o1 [:in :order/status #{:open :placed}]))
    (is (holds? :line l10 [:< :line/quantity 3]))
    (is (not (holds? :line l10 [:> :line/quantity 3])))
    (is (holds? :order o1 [:and [:= :order/status :open] [:not [:= :order/status :placed]]]))
    (is (holds? :order o1 [:or false true])))
  (testing "a literal nil is a value; a computed nil equals nothing"
    (is (holds? :order o1 [:= :order/shipped-to nil]))
    (is (not (holds? :order o1 [:= :order/shipped-to [:param :p]] {:params {:p nil}})))
    (is (not (holds? :order o1 [:< :order/shipped-to "z"]))))
  (testing "a parameter tested itself"
    (is (holds? :order o1 [:= [:param :p] 3] {:params {:p 3}}))
    (is (holds? :order o1 [:in [:param :p] #{3 4}] {:params {:p 3}}))))

(deftest crossing
  (testing "a reference reaches the entity it names"
    (is (holds? :line l10 [:some :line/order [:= :order/status :open]])))
  (testing "a relation reaches the entities naming this one"
    (is (holds? :order o1 [:some :order/lines [:= :line/status :void]]))
    (is (not (holds? :order o1 [:some :order/lines [:= :line/quantity 1]]))))
  (testing "an embedding reaches the value it holds"
    (is (holds? :order o1 [:some :order/address [:= :address/city "Ghent"]])))
  (testing "at most n of what is reached"
    (is (holds? :order o1 [:at-most 2 :order/lines true]))
    (is (not (holds? :order o1 [:at-most 1 :order/lines true])))
    (is (holds? :order o1 [:at-most 1 :order/lines [:= :line/status :live]])))
  (testing "an input value shape crosses its references into the world"
    (is (holds? :ship {:ship/order 2} [:some :ship/order [:= :order/status :placed]]))
    (is (not (holds? :ship {:ship/order 99} [:some :ship/order true])))))

(deftest operands
  (testing "a path compares one attribute with another, through what it crosses"
    (is (holds? :line l10 [:= [:path :line/order :order/address :address/city] "Ghent"]))
    (is (not (holds? :order o1 [:= :order/shipped-to [:path :order/address :address/city]])))
    (is (holds? :order (assoc o1 :order/shipped-to "Ghent")
                [:= :order/shipped-to [:path :order/address :address/city]])))
  (testing "before and arithmetic read the world before"
    (let [after (assoc-in world [:line 10 :line/quantity] 3)]
      (is (c/holds? {:vocab toy/vocab :world after :before world} :line (get-in after [:line 10])
                    [:= :line/quantity [:+ [:before :line/quantity] 1]]))
      (is (not (c/holds? {:vocab toy/vocab :world world :before world} :line l10
                         [:= :line/quantity [:+ [:before :line/quantity] 1]])))))
  (testing "before reads through a single embedding, from the entity that holds it"
    (let [moved (assoc-in world [:order 1 :order/address :address/city] "Lyon")
          ctx (fn [now] {:vocab toy/vocab :world now :before world})
          same [:some :order/address [:= :address/city [:before :address/city]]]]
      (is (c/holds? (ctx world) :order o1 same))
      (is (not (c/holds? (ctx moved) :order (get-in moved [:order 1]) same)))
      (testing "and from a reference into that entity"
        (is (not (c/holds? (ctx moved) :line (get-in moved [:line 10])
                           [:some :line/order same]))))
      (testing "a value reached with nothing before it reads nil, which equals nothing"
        (is (not (c/holds? {:vocab toy/vocab :world world :before {}} :order o1 same))))))
  (testing "each-before: what a relation held before meets the condition now"
    (let [after (-> world
                    (assoc-in [:line 10 :line/status] :void)
                    (assoc-in [:line 10 :line/order] 2))]
      (is (c/holds? {:vocab toy/vocab :world after :before world} :order o1
                    [:each-before :order/lines [:= :line/status :void]]))
      (is (not (c/holds? {:vocab toy/vocab :world after :before world} :order o1
                         [:some :order/lines [:= :line/id 10]]))))))

(deftest well-formedness
  (is (= [] (c/problems toy/vocab :order [:some :order/lines [:= :line/status :live]])))
  (is (= [] (c/problems toy/vocab :add-line [:= [:param :add-line/quantity] 1] #{:add-line/quantity})))
  (is (= [{:problem :no-attribute :key :order/colour :at :order}]
         (c/problems toy/vocab :order [:= :order/colour :red])))
  (is (= [{:problem :not-here :key :line/status :at :order}]
         (c/problems toy/vocab :order [:= :line/status :live])))
  (is (= [{:problem :not-crossable :key :order/status :at :order}]
         (c/problems toy/vocab :order [:some :order/status true])))
  (is (= [{:problem :not-a-value :key :order/status :value :lost}]
         (c/problems toy/vocab :order [:in :order/status #{:open :lost}])))
  (is (= [{:problem :unknown-param :param :nope}]
         (c/problems toy/vocab :ship [:= :ship/order [:param :nope]] #{:ship/order})))
  (is (= [{:problem :not-crossable :key :order/status :at :order}]
         (c/problems toy/vocab :order [:= [:path :order/status :address/city] "Ghent"])))
  (is (= [{:problem :before-without-identity :at :ship}]
         (c/problems toy/vocab :ship [:= :ship/order [:before :ship/order]])))
  (is (= [] (c/problems toy/vocab :order
                        [:some :order/address [:= :address/city [:before :address/city]]])))
  (is (= [] (c/problems toy/vocab :line
                        [:some :line/order [:some :order/address [:= :address/city [:before :address/city]]]])))
  (is (= [{:problem :before-without-identity :at :address}]
         (c/problems toy/vocab :address [:= :address/city [:before :address/city]]))
      "a value shape known from nowhere has no before")
  (is (= [{:problem :unknown-operator :op :maybe}]
         (c/problems toy/vocab :order [:maybe :order/status]))))

(deftest normal-form
  (is (= [:and [:= :a 1] [:= :b 2]] (c/normalize [:and [:= :b 2] true [:and [:= :a 1]]])))
  (is (false? (c/normalize [:and [:= :a 1] false])))
  (is (= [:= :a 1] (c/normalize [:or false [:= :a 1] [:= :a 1]])))
  (is (false? (c/normalize [:some :k false])))
  (is (true? (c/normalize [:at-most 0 :k false])))
  (is (= [:each-before :k false] (c/normalize [:each-before :k [:and false]]))))
