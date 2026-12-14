(ns verdict.model-test
  "The model alone: admission and the order its reasons are given in,
   named outcomes, consequences in order, multiplicity as invariants, the
   world diff up to renaming, and the problems read from declarations."
  (:require
   [clojure.test :refer [deftest is testing]]
   [lexicon.core :as lexicon]
   [verdict.model :as m]
   [verdict.toy :as toy]))

(def ix (m/index toy/domain {:time toy/time-decl}))

(def world
  {:clock {"clock" {:clock/id "clock" :clock/now 0}}
   :order {1 {:order/id 1 :order/status :open :order/address {:address/city "Lyon"}}
           2 {:order/id 2 :order/status :placed :order/address {:address/city "Ghent"} :order/ship-by 30}}
   :line {1 {:line/id 1 :line/order 2 :line/quantity 1 :line/status :live}}
   :parcel {}})

(deftest admission-gives-the-first-reason
  (testing "requirements are checked in the order declared, a group spelled out"
    (let [adm (m/admission ix world :order/place {:o 2})]
      (is (false? (:admitted? adm)))
      (is (= :not-open (:reason adm)))
      (is (:exact? adm))
      (is (= [:where 'order/open 'order/has-a-live-line :moves] (map :check (:checks adm))))
      (is (= [true false true false] (map :passed? (:checks adm))) "every check is decided")))
  (testing "an order with no line is refused for that, once it is open"
    (is (= :empty (:reason (m/admission ix world :order/place {:o 1})))))
  (testing "a guard that binds nothing, and names no reason, leaves the reason open"
    (let [adm (m/admission ix world :order/ship {:o 9})]
      (is (false? (:admitted? adm)))
      (is (nil? (:reason adm)))
      (is (not (:exact? adm)) "so the system may give any reason")))
  (testing "admitted, with its binding"
    (let [adm (m/admission ix (assoc-in world [:line 2] {:line/id 2 :line/order 1 :line/quantity 1 :line/status :live})
                           :order/place {:o 1})]
      (is (:admitted? adm))
      (is (= 30 (get-in adm [:binding '?by]))))))

(deftest a-named-outcome-is-the-first-that-applies
  (let [{w :world c :case} (m/execute ix world :order/cancel {:o 2})]
    (is (= "it was placed: its refund is owed" c))
    (is (= :owed (get-in w [:order 2 :order/refund])))
    (is (= :void (get-in w [:line 1 :line/status])) "and what follows, in the same step"))
  (is (= "it was open: nothing was paid" (:case (m/execute ix world :order/cancel {:o 1})))))

(deftest consequences-run-in-their-order
  (let [w (assoc world :parcel {7 {:parcel/id 7 :parcel/orders #{2}}})
        {:keys [trace] w' :world} (m/execute ix w :order/cancel {:o 2})]
    (is (= [:order/cancel :order/a-cancelled-order-voids-its-lines
            :order/a-cancelled-order-leaves-its-parcel :order/an-empty-parcel-is-unpacked]
           (map :by trace)))
    (is (= {} (:parcel w')))))

(deftest time-passing-sets-off-what-waits-for-it
  (let [{:keys [trace] w :world} (m/execute ix world :time/passes {:by 40})]
    (is (= 40 (get-in w [:clock "clock" :clock/now])))
    (is (= [:time/passes :order/a-late-order-is-cancelled :order/a-cancelled-order-voids-its-lines] (map :by trace)))
    (is (= :cancelled (get-in w [:order 2 :order/status]))))
  (testing "a deadline the clock has not reached sets off nothing"
    (is (= [:time/passes] (map :by (:trace (m/execute ix world :time/passes {:by 10})))))))

(deftest what-is-owed
  (is (= [{:obligation :order/owes-packing :action :parcel/pack :input {:os #{2}}}]
         (m/owed ix world)))
  (is (m/discharges? (first (m/obligations-held ix world)) {:action :parcel/pack :input {:os #{2 3}}})
      "a packing that holds the order discharges it, whatever else it holds"))

(deftest multiplicity-is-invariants
  (is (= [:parcel/orders.at-least-one :parcel/orders.inverse-at-most-one]
         (map :name (filter :multiplicity (:invariants ix)))))
  (let [w (assoc world :parcel {7 {:parcel/id 7 :parcel/orders #{2}}
                                8 {:parcel/id 8 :parcel/orders #{2}}
                                9 {:parcel/id 9}})]
    (is (= #{[:parcel/orders.at-least-one [9]] [:parcel/orders.inverse-at-most-one [2]]}
           (set (map (juxt :invariant :tuple) (m/violations ix w)))))
    (is (= :order-in-two-parcels
           (:system (first (filter #(= :parcel/orders.inverse-at-most-one (:invariant %)) (m/violations ix w)))))
        "under the system's own name")))

(deftest the-world-diff-is-up-to-renaming
  (let [before world
        predicted (assoc-in world [:parcel "parcel*0"] {:parcel/id "parcel*0" :parcel/orders #{2}})
        actual (assoc-in world [:parcel 7] {:parcel/id 7 :parcel/orders #{2}})]
    (is (= [[:parcel "parcel*0" :exists true false] [:parcel 7 :exists false true]]
           (m/world-diff ix predicted actual)))
    (let [d (m/world-diff ix predicted actual {:before before})]
      (is (= [] d))
      (is (= {:parcel {7 "parcel*0"}} (:renaming (meta d)))))
    (testing "an id the input supplied is the system's to keep"
      (let [p (assoc-in world [:order 3] {:order/id 3 :order/status :open :order/address {:address/city "Lyon"}})
            a (assoc-in world [:order 4] {:order/id 4 :order/status :open :order/address {:address/city "Lyon"}})]
        (is (= [] (m/world-diff ix p a {:before before})))
        (is (seq (m/world-diff ix p a {:before before :pinned {:order #{3}}})))))
    (testing "renaming is typed: an order's id is not a parcel's"
      (let [p (assoc-in predicted [:order 7] {:order/id 7 :order/status :open :order/address {:address/city "Lyon"}})
            a (-> actual
                  (assoc-in [:order 7] {:order/id 7 :order/status :open :order/address {:address/city "Lyon"}}))]
        (is (= [] (m/world-diff ix p a {:before before :pinned {:order #{7}}})))))
    (testing "a difference that is not a renaming is read under the best pairing"
      (let [a (assoc-in world [:parcel 7] {:parcel/id 7 :parcel/orders #{1 2}})]
        (is (= [[:parcel "parcel*0" :parcel/orders #{2} #{1 2}]]
               (m/world-diff ix predicted a {:before before})))))))

;; ── the problems read from declarations ─────────────────────────────────────

(def Door
  [:map
   [:door/id :int]
   [:door/state {:lexicon/lifecycle {:initial #{:shut}
                                     :edges {:shut #{:open :locked} :open #{:shut} :locked #{:jammed} :broken #{:shut}}
                                     :terminal #{}}}
    [:enum :shut :open :locked :jammed :broken]]
   [:door/due {:optional true} :int]])

(def Key
  [:map
   [:key/id :int]
   [:key/doors {:lexicon/ref :door :lexicon/card [0 :n]} [:set :int]]
   [:key/spare {:optional true :lexicon/ref :door :lexicon/card [2 :n]} [:set :int]]])

(def DoorLife
  '{:lexicon/behaviour :door
    :lexicon/requirements
    [{:name door/shut :doc "It is shut." :params [?d] :refusal :not-shut :holds [[?d :door/state :shut]]}
     {:name door/unused :doc "Nothing asks this." :params [?d] :refusal :nope :holds [[?d :door/state :open]]}]
    :lexicon/actions
    [{:name :door/open :doc "A guest opens a shut door." :by :guest :input [[:d ?d [:ref :door]]]
      :requires [(door/shut ?d)] :moves {?d {:door/state [:shut :open]}}}
     {:name :door/close :doc "The keeper closes it." :by :keeper :input [[:d ?d [:ref :door]]]
      :moves {?d {:door/state [:open :shut]}}}
     {:name :door/lock :doc "The keeper locks a painted door." :by :keeper :input [[:d ?d [:ref :door]]]
      :where [[?d :door/colour _] (painted ?d)] :moves {?d {:door/state [:shut :locked]}}}]
    :lexicon/consequences
    [{:name :door/a-broken-door-is-reported :doc "A broken door is reported." :when [:becomes ?d :door/state :broken] :then []}
     {:name :door/a-due-door-is-checked :doc "A door is checked when due." :when [:passes ?d :door/due] :then []}]
    :lexicon/obligations
    [{:name :door/owes-closing :doc "A guest owes closing an open door." :actor :guest
      :whenever [[?d :door/state :open]] :owes [[:door/close {:d ?d}]]}]})

(def doors
  (lexicon/domain (lexicon/vocabulary [Door Key])
                  {:behaviour [DoorLife]
                   :actors ['{:lexicon/actor :guest} '{:lexicon/actor :keeper}]}))

(deftest the-shop-has-no-problems
  (is (= [] (m/problems ix)))
  (is (= [{:problem :passes-without-a-clock :consequence :order/a-late-order-is-cancelled}
          {:problem :clock-without-time :clock :clock/now}]
         (m/problems (m/index toy/domain)))
      "unless its clock is never placed"))

(deftest problems-read-from-the-declarations
  (let [ps (set (m/problems (m/index doors)))]
    (testing "a word a condition names that does not exist"
      (is (contains? ps {:problem :unknown-attribute :at [:action :door/lock :where] :attribute :door/colour}))
      (is (contains? ps {:problem :undefined-rule :rule 'painted})))
    (testing "every lifecycle edge is taken by something"
      (is (contains? ps {:problem :edge-unenacted :attribute :door/state :from :locked :to :jammed}))
      (is (contains? ps {:problem :edge-unenacted :attribute :door/state :from :broken :to :shut})))
    (testing "every state that is not terminal has a way out"
      (is (contains? ps {:problem :state-without-exit :attribute :door/state :state :jammed})))
    (testing "every requirement is required by something"
      (is (contains? ps {:problem :requirement-unused :requirement 'door/unused})))
    (testing "every obligation can be discharged by its actor"
      (is (contains? ps {:problem :obligation-undischargeable :obligation :door/owes-closing :actor :guest})))
    (testing "every multiplicity is well formed"
      (is (contains? ps {:problem :multiplicity-ill-formed :attribute :key/doors :bound :card :issue :says-nothing}))
      (is (contains? ps {:problem :multiplicity-ill-formed :attribute :key/spare :bound :card :issue :min-not-0-or-1})))
    (testing "a consequence waits for what can happen"
      (is (contains? ps {:problem :trigger-state-never-entered :consequence :door/a-broken-door-is-reported
                         :attribute :door/state :state :broken}))
      (is (contains? ps {:problem :passes-without-a-clock :consequence :door/a-due-door-is-checked})))
    (is (= 11 (count ps)) "and nothing else")))
