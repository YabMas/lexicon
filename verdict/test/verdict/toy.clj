(ns verdict.toy
  "A toy system for verdict's tests: a shop takes orders, an order holds up to
   three lines, and it is placed, shipped and delivered or cancelled. The
   vocabulary and the operations are declared as data; the system is a small
   event-sourced decide/evolve over plain unqualified maps, which the adapter
   joins to the declarations. A set of MUTANTS plants one defect each, so a
   test can show which check catches it."
  (:require
   [lexicon.core :as lexicon]))

;; ── the vocabulary ──────────────────────────────────────────────────────────

(def Address
  [:map {:lexicon/value true}
   [:address/city [:enum "Ghent" "Lyon"]]])

(def Order
  [:map
   [:order/id :int]
   [:order/status [:enum :open :placed :shipped :delivered :cancelled]]
   [:order/address Address]
   [:order/shipped-to [:maybe :string]]
   [:order/lines {:optional true :lexicon/many :line/order} [:* :int]]])

(def Line
  [:map
   [:line/id :int]
   [:line/order {:lexicon/ref :order :lexicon/parent true} :int]
   [:line/quantity :int]
   [:line/status [:enum :live :void]]])

(def shop (lexicon/vocabulary [Address Order Line] {:name :shop}))

;; ── the operations' inputs ──────────────────────────────────────────────────

(def OpenOrder
  [:map {:lexicon/value true}
   [:open-order/order {:lexicon/ref :order :verdict/mint true} :int]
   [:open-order/city [:enum "Ghent" "Lyon"]]])

(def AddLine
  [:map {:lexicon/value true}
   [:add-line/line {:lexicon/ref :line :verdict/mint true} :int]
   [:add-line/order {:lexicon/ref :order} :int]
   [:add-line/quantity [:int {:min 1 :max 5}]]])

(def Bump [:map {:lexicon/value true} [:bump/line {:lexicon/ref :line} :int]])
(def Place [:map {:lexicon/value true} [:place/order {:lexicon/ref :order} :int]])
(def Ship [:map {:lexicon/value true} [:ship/order {:lexicon/ref :order} :int]])
(def Cancel [:map {:lexicon/value true} [:cancel/order {:lexicon/ref :order} :int]])
(def Delivered [:map {:lexicon/value true} [:delivered/order {:lexicon/ref :order} :int]])

(def vocab
  (lexicon/vocabulary [OpenOrder AddLine Bump Place Ship Cancel Delivered]
                      {:name :shop.operations :uses [shop]}))

;; ── the operations ──────────────────────────────────────────────────────────

(def operations
  [{:operation/name :order/open
    :operation/by :customer
    :operation/input :open-order
    :operation/on :open-order/order
    :operation/ensures [:some :open-order/order
                        [:and [:= :order/status :open]
                         [:= [:path :order/address :address/city] [:param :open-order/city]]]]
    :operation/enacts :open}

   {:operation/name :line/add
    :operation/by :customer
    :operation/input :add-line
    :operation/on :add-line/order
    :operation/requires [:some :add-line/order [:and [:= :order/status :open]
                                                [:at-most 2 :order/lines true]]]
    :operation/ensures [:some :add-line/line
                        [:and [:= :line/status :live]
                         [:= :line/quantity [:param :add-line/quantity]]
                         [:= :line/order [:param :add-line/order]]]]
    :operation/enacts :add-line}

   {:operation/name :line/bump
    :operation/by :customer
    :operation/input :bump
    :operation/on :bump/line
    :operation/requires [:some :bump/line [:and [:= :line/status :live] [:< :line/quantity 9]
                                           [:some :line/order [:= :order/status :open]]]]
    :operation/ensures [:some :bump/line [:= :line/quantity [:+ [:before :line/quantity] 1]]]
    :operation/enacts :bump}

   {:operation/name :order/place
    :operation/by :customer
    :operation/input :place
    :operation/on :place/order
    :operation/requires [:some :place/order [:and [:= :order/status :open]
                                             [:some :order/lines [:= :line/status :live]]]]
    :operation/ensures [:some :place/order [:= :order/status :placed]]
    :operation/enacts :place}

   {:operation/name :order/ship
    :operation/by :warehouse
    :operation/input :ship
    :operation/on :ship/order
    :operation/requires [:some :ship/order [:= :order/status :placed]]
    :operation/ensures [:some :ship/order [:and [:= :order/status :shipped]
                                           [:= :order/shipped-to [:path :order/address :address/city]]]]
    :operation/enacts :ship}

   {:operation/name :order/cancel
    :operation/by :customer
    :operation/input :cancel
    :operation/on :cancel/order
    :operation/requires [:some :cancel/order [:in :order/status #{:open :placed}]]
    :operation/ensures [:some :cancel/order [:and [:= :order/status :cancelled]
                                             [:each-before :order/lines [:= :line/status :void]]]]
    :operation/enacts :cancel}

   ;; a carrier reports a fact; the shop records it without checking, and the
   ;; carrier only ever reports an order that was shipped
   {:operation/name :order/delivered
    :operation/by :carrier
    :operation/input :delivered
    :operation/on :delivered/order
    :operation/assumes [:some :delivered/order [:= :order/status :shipped]]
    :operation/ensures [:some :delivered/order [:= :order/status :delivered]]
    :operation/enacts :delivered}])

(def invariants
  [{:invariant/name :order/placed-has-a-live-line
    :invariant/on :order
    :invariant/holds [:or [:in :order/status #{:open :cancelled}]
                      [:some :order/lines [:= :line/status :live]]]
    :invariant/system :placed-without-lines}
   {:invariant/name :order/at-most-three-lines
    :invariant/on :order
    :invariant/holds [:at-most 3 :order/lines true]
    :invariant/system :too-many-lines}
   {:invariant/name :order/delivered-was-shipped
    :invariant/on :order
    :invariant/holds [:or [:not [:= :order/status :delivered]] [:not [:= :order/shipped-to nil]]]}
   {:invariant/name :line/void-only-when-cancelled
    :invariant/on :line
    :invariant/holds [:or [:= :line/status :live] [:some :line/order [:= :order/status :cancelled]]]}])

;; ── the system: decide and evolve over plain maps ───────────────────────────

(def empty-state {:orders {} :lines {}})

(defn- lines-of [state o] (filter #(= o (:order (val %))) (:lines state)))
(defn- live-lines [state o] (filter #(= :live (:status (val %))) (lines-of state o)))

(defn- refuse [reason] {:refused {:reason reason}})

(defn decide
  [mutants state {:keys [type order line] :as cmd}]
  (let [status (get-in state [:orders order :status])]
    (case type
      :open (if (get-in state [:orders order])
              (refuse :exists)
              {:events [{:event :opened :order order :city (:city cmd)}]})
      :add-line (cond (not= :open status) (refuse :not-open)
                      (>= (count (lines-of state order)) 3) (refuse :full)
                      :else {:events [{:event :line-added :line line :order order :quantity (:quantity cmd)}]})
      :bump (let [{l-status :status q :quantity o :order} (get-in state [:lines line])]
              (cond (not= :live l-status) (refuse :not-live)
                    (>= q 9) (refuse :at-most)
                    (not= :open (get-in state [:orders o :status])) (refuse :not-open)
                    :else {:events [{:event :bumped :line line}]}))
      :place (cond (not= :open status) (refuse :not-open)
                   (< (count (live-lines state order)) (if (mutants :place-needs-two) 2 1)) (refuse :empty)
                   :else {:events [{:event :placed :order order}]})
      :ship (if (or (= :placed status) (and (mutants :ship-unplaced) (= :open status)))
              {:events [{:event :shipped :order order}]}
              (refuse :not-placed))
      :cancel (if (#{:open :placed} status)
                {:events [{:event :cancelled :order order}]}
                (refuse :not-cancellable))
      :delivered (if status
                   {:events [{:event :delivered :order order}]}
                   (refuse :no-such-order)))))

(defn evolve
  [mutants state {:keys [event order line] :as e}]
  (case event
    :opened (assoc-in state [:orders order] {:status :open :city (:city e) :shipped-to nil})
    :line-added (assoc-in state [:lines line] {:order order :quantity (:quantity e) :status :live})
    :bumped (update-in state [:lines line :quantity] + (if (mutants :bump-twice) 2 1))
    :placed (assoc-in state [:orders order :status] :placed)
    :shipped (cond-> (-> state
                         (assoc-in [:orders order :status] :shipped)
                         (assoc-in [:orders order :shipped-to] (get-in state [:orders order :city])))
               (mutants :ship-voids-lines)
               (update :lines #(into {} (map (fn [[id l]] [id (cond-> l (= order (:order l)) (assoc :status :void))])) %)))
    :cancelled (-> state
                   (assoc-in [:orders order :status] :cancelled)
                   (update :lines #(into {} (map (fn [[id l]] [id (cond-> l (= order (:order l)) (assoc :status :void))])) %)))
    :delivered (assoc-in state [:orders order :status] :delivered)))

(defn fold [mutants events] (reduce #(evolve mutants %1 %2) empty-state events))

(defn violations
  "The shop's own invariant check."
  [mutants state]
  (set (concat
        (for [[o {:keys [status]}] (:orders state)
              :when (and (#{:placed :shipped :delivered} status) (empty? (live-lines state o)))]
          :placed-without-lines)
        (for [[o _] (:orders state)
              :when (> (count (lines-of state o)) (if (mutants :system-misreads) 2 3))]
          :too-many-lines))))

;; ── the adapter ─────────────────────────────────────────────────────────────

(defn project
  "The shop's state in the vocabulary's words."
  [state]
  {:order (into {} (for [[id {:keys [status city shipped-to]}] (:orders state)]
                     [id {:order/id id :order/status status :order/address {:address/city city}
                          :order/shipped-to shipped-to}]))
   :line (into {} (for [[id {:keys [order quantity status]}] (:lines state)]
                    [id {:line/id id :line/order order :line/quantity quantity :line/status status}]))})

(defn enact
  [{:operation/keys [enacts]} input _state]
  (let [v (fn [k] (some (fn [[ik x]] (when (= k (name ik)) x)) input))]
    (case enacts
      :open {:type :open :order (v "order") :city (v "city")}
      :add-line {:type :add-line :line (v "line") :order (v "order") :quantity (v "quantity")}
      :bump {:type :bump :line (v "line")}
      (:place :ship :cancel :delivered) {:type enacts :order (v "order")})))

(defn adapter
  "The shop's adapter, with `mutants` planted."
  ([] (adapter #{}))
  ([mutants]
   {:init (constantly empty-state)
    :step (fn [state cmd]
            (let [{:keys [events refused]} (decide mutants state cmd)]
              (if refused
                {:state state :admitted? false :refusal refused :events []}
                (let [s (reduce #(evolve mutants %1 %2) state events)]
                  {:state (cond-> s
                            (and (mutants :sloppy-state) (= :cancel (:type cmd)))
                            (assoc-in [:orders (:order cmd) :refund] :owed))
                   :admitted? true :events events}))))
    :project project
    :enact enact
    :consistent? (fn [state events] (= state (fold mutants events)))
    :violations (partial violations mutants)}))

(defn spec
  ([] (spec #{}))
  ([mutants] {:vocab vocab :operations operations :invariants invariants :adapter (adapter mutants)}))
