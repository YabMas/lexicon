(ns verdict.toy
  "A toy system for verdict's tests: a shop takes orders of up to three lines;
   an order is placed with a deadline to ship by, packed into a parcel,
   shipped and delivered, or cancelled, by the customer or by its deadline
   passing. The vocabulary and its behaviour are declared with Lexicon; the
   system is a small event-sourced decide/evolve over plain unqualified maps,
   which the adapter joins to the declarations.

   MUTANTS plant one defect each, so a test can show which check catches it:
   in the system; for `:place-empty` in the system and the declarations
   alike; for `:declared-open-as-placed` in the declarations alone."
  (:require
   [lexicon.core :as lexicon]))

;; ── the vocabulary ──────────────────────────────────────────────────────────

(def Clock
  [:map
   [:clock/id :string]
   [:clock/now {:doc "the time now"} :int]])

(def Address
  [:map {:lexicon/value true}
   [:address/city [:enum "Ghent" "Lyon"]]])

(def Order
  [:map
   [:order/id :int]
   [:order/status {:doc "where it is in its life"
                   :lexicon/lifecycle {:doc "placed, shipped and delivered, unless it is cancelled first"
                                       :initial #{:open}
                                       :edges {:open #{:placed :cancelled}
                                               :placed #{:shipped :cancelled}
                                               :shipped #{:delivered}}
                                       :terminal #{:delivered :cancelled}}}
    [:enum :open :placed :shipped :delivered :cancelled]]
   [:order/address {:doc "where it goes"} Address]
   [:order/shipped-to {:optional true :doc "the city it was shipped to"} :string]
   [:order/ship-by {:optional true :doc "when it must have shipped, once placed"} :int]
   [:order/refund {:optional true :doc "owed when a placed order is cancelled"} [:enum :owed]]
   [:order/lines {:optional true :lexicon/many :line/order} [:* :int]]])

(def Line
  [:map
   [:line/id :int]
   [:line/order {:lexicon/ref :order :lexicon/parent true} :int]
   [:line/quantity [:int {:min 1 :max 9}]]
   [:line/status {:lexicon/lifecycle {:initial #{:live} :edges {:live #{:void}} :terminal #{:void}}}
    [:enum :live :void]]])

(def Parcel
  [:map
   [:parcel/id :int]
   [:parcel/orders {:lexicon/ref :order :lexicon/card [1 :n] :lexicon/inverse [0 1]
                    :verdict/system {:inverse-at-most-one :order-in-two-parcels}
                    :doc "the orders packed in it"}
    [:set :int]]])

(def shop (lexicon/vocabulary [Clock Address Order Line Parcel] {:name :shop}))

(def views
  (lexicon/views shop {:customer/order [:order/id :order/status :order/address]
                       :warehouse/order [:order/id :order/status :order/ship-by]
                       :warehouse/parcel [:parcel/id {:parcel/orders [:order/status]}]}))

;; ── the behaviour ───────────────────────────────────────────────────────────

(def OrderLife
  '{:lexicon/behaviour :order
    :lexicon/doc "An order of up to three lines, placed with a deadline to ship by."
    :lexicon/requirements
    [{:name order/open :doc "It is open." :params [?o] :refusal :not-open :holds [[?o :order/status :open]]}
     {:name order/room-for-a-line :doc "It has fewer than three lines." :params [?o] :refusal :full
      :holds [(not [?a :line/order ?o] [?b :line/order ?o] [(< ?a ?b)] [?c :line/order ?o] [(< ?b ?c)])]}
     {:name order/has-a-live-line :doc "It has a live line." :params [?o] :refusal :empty
      :holds [[?l :line/order ?o] [?l :line/status :live]]}
     {:name order/placeable :doc "It is open, with something in it." :params [?o]
      :all [order/open order/has-a-live-line]}
     {:name order/placed :doc "It is placed." :params [?o] :refusal :not-placed :holds [[?o :order/status :placed]]}
     {:name order/packed :doc "It is packed in a parcel." :params [?o] :refusal :not-packed
      :holds [[?p :parcel/orders ?o]]}
     {:name order/cancellable :doc "It is open or placed." :params [?o] :refusal :not-cancellable
      :holds [[?o :order/status ?s] [(contains? #{:open :placed} ?s)]]}]
    :lexicon/actions
    [{:name :order/open
      :doc "A customer opens an order to a city."
      :by :customer
      :input [[:o ?o [:mint :order]] [:city ?city [:schema :address/city]]]
      :effects [[:create ?o :order {:order/status :open :order/address {:address/city ?city}}]]}
     {:name :order/place
      :doc "A customer places an open order with a live line; it must ship within 30."
      :by :customer
      :input [[:o ?o [:ref :order]]]
      :where [["clock" :clock/now ?now] [(+ ?now 30) ?by]]
      :requires [(order/placeable ?o)]
      :moves {?o {:order/status [:open :placed]}}
      :effects [[:set ?o :order/ship-by ?by]]}
     {:name :order/ship
      :doc "The warehouse ships a placed order, once packed, to its city."
      :by :warehouse
      :input [[:o ?o [:ref :order]]]
      :where [[?o :order/address ?a] [(get ?a :address/city) ?city]]
      :requires [(order/placed ?o) (order/packed ?o)]
      :moves {?o {:order/status [:placed :shipped]}}
      :effects [[:set ?o :order/shipped-to ?city]]}
     {:name :order/cancel
      :doc "A customer cancels an order that has not shipped."
      :by :customer
      :input [[:o ?o [:ref :order]]]
      :requires [(order/cancellable ?o)]
      :cases [{:case "it was open: nothing was paid"
               :where [[?o :order/status :open]]
               :moves {?o {:order/status [:open :cancelled]}}}
              {:case "it was placed: its refund is owed"
               :where [[?o :order/status :placed]]
               :moves {?o {:order/status [:placed :cancelled]}}
               :effects [[:set ?o :order/refund :owed]]}]}
     {:name :order/delivered
      :doc "A carrier reports an order delivered. The shop records it unchecked."
      :by :carrier
      :input [[:o ?o [:ref :order]]]
      :moves {?o {:order/status [:shipped :delivered]}}}]
    :lexicon/consequences
    [{:name :order/a-cancelled-order-voids-its-lines
      :doc "Cancelling an order voids every live line of it."
      :when [:becomes ?o :order/status :cancelled]
      :order 1
      :where [[?l :line/order ?o] [?l :line/status :live]]
      :moves {?l {:line/status [:live :void]}}}
     {:name :order/a-cancelled-order-leaves-its-parcel
      :doc "A cancelled order is taken out of its parcel."
      :when [:becomes ?o :order/status :cancelled]
      :order 2
      :where [[?p :parcel/orders ?o]]
      :then [[:remove ?p :parcel/orders ?o]]}
     {:name :order/an-empty-parcel-is-unpacked
      :doc "A parcel left with no order is unpacked."
      :when [:becomes ?o :order/status :cancelled]
      :order 3
      :where [[?p :parcel/id _] (not [?p :parcel/orders _])]
      :then [[:delete ?p :parcel]]}
     {:name :order/a-late-order-is-cancelled
      :doc "A placed order still unshipped when its deadline passes is cancelled, and refunded."
      :when [:passes ?o :order/ship-by]
      :where [[?o :order/status :placed]]
      :moves {?o {:order/status [:placed :cancelled]}}
      :then [[:set ?o :order/refund :owed]]}]
    :lexicon/obligations
    [{:name :order/owes-packing
      :doc "The warehouse owes every placed order a parcel."
      :actor :warehouse
      :whenever [[?o :order/status :placed] (not [?p :parcel/orders ?o])]
      :owes [[:parcel/pack {:os #{?o}}]]}
     {:name :order/owes-shipping
      :doc "The warehouse owes every packed order its shipping."
      :actor :warehouse
      :whenever [[?o :order/status :placed] [?p :parcel/orders ?o]]
      :owes [[:order/ship {:o ?o}]]}
     {:name :order/owes-delivery
      :doc "A carrier owes every shipped order its delivery."
      :actor :carrier
      :whenever [[?o :order/status :shipped]]
      :owes [[:order/delivered {:o ?o}]]}]
    :lexicon/invariants
    [{:name :order/placed-has-a-live-line :system :placed-without-lines
      :doc "An order past open, and not cancelled, has a live line."
      :about [?o :order]
      :violation [[?o :order/status ?s] [(contains? #{:placed :shipped :delivered} ?s)]
                  (not [?l :line/order ?o] [?l :line/status :live])]}
     {:name :order/at-most-three-lines :system :too-many-lines
      :doc "An order holds at most three lines."
      :about [?o :order]
      :violation [[?a :line/order ?o] [?b :line/order ?o] [(< ?a ?b)] [?c :line/order ?o] [(< ?b ?c)]
                  [?d :line/order ?o] [(< ?c ?d)]]}
     {:name :order/shipped-has-a-destination
      :doc "A shipped order says where it went."
      :about [?o :order]
      :violation [[?o :order/status ?s] [(contains? #{:shipped :delivered} ?s)] [(missing? ?o :order/shipped-to)]]}]})

(def LineLife
  '{:lexicon/behaviour :line
    :lexicon/requirements
    [{:name line/live :doc "It is live." :params [?l] :refusal :not-live :holds [[?l :line/status :live]]}
     {:name line/below-nine :doc "Its quantity is below nine." :params [?l] :refusal :at-most
      :holds [[?l :line/quantity ?q] [(< ?q 9)]]}]
    :lexicon/actions
    [{:name :line/add
      :doc "A customer adds a line to an open order with room for it."
      :by :customer
      :input [[:l ?l [:mint :line]] [:o ?o [:ref :order]] [:quantity ?q [:schema [:int {:min 1 :max 5}]]]]
      :requires [(order/open ?o) (order/room-for-a-line ?o)]
      :effects [[:create ?l :line {:line/order ?o :line/quantity ?q :line/status :live}]]}
     {:name :line/bump
      :doc "A customer asks for one more of a live line, while its order is open."
      :by :customer
      :input [[:l ?l [:ref :line]]]
      :where [[?l :line/order ?o] [?l :line/quantity ?q] [(inc ?q) ?q2]]
      :requires [(line/live ?l) (line/below-nine ?l) (order/open ?o)]
      :effects [[:set ?l :line/quantity ?q2]]}]
    :lexicon/invariants
    [{:name :line/void-only-when-cancelled
      :doc "A line is void only in a cancelled order."
      :about [?l :line]
      :violation [[?l :line/status :void] [?l :line/order ?o] (not [?o :order/status :cancelled])]}]})

(def ParcelLife
  '{:lexicon/behaviour :parcel
    :lexicon/requirements
    [{:name parcel/some-orders :doc "It packs an order or more." :params [?os] :refusal :empty-parcel
      :holds [[(count ?os) ?n] [(> ?n 0)]]}
     {:name parcel/placed-orders :doc "Every order it packs is placed." :params [?os] :refusal :order-not-placed
      :holds [(not [(identity ?os) [?o ...]] (not [?o :order/status :placed]))]}
     {:name parcel/unpacked-orders :doc "No order it packs is in a parcel already." :params [?os]
      :refusal :order-packed
      :holds [(not [(identity ?os) [?o ...]] [?p :parcel/orders ?o])]}]
    :lexicon/actions
    [{:name :parcel/pack
      :doc "The warehouse packs placed orders into a parcel, whose id the shop chooses."
      :by :warehouse
      :input [[:os ?os [:refs :order {:max 3}]]]
      :requires [(parcel/some-orders ?os) (parcel/placed-orders ?os) (parcel/unpacked-orders ?os)]
      :effects [[:create _ :parcel {:parcel/orders ?os}]]}]})

(def Customer
  '{:lexicon/actor :customer :doc "Opens, fills, places and cancels orders." :sees [:customer/order]})

(def Warehouse
  '{:lexicon/actor :warehouse :doc "Packs and ships placed orders." :sees [:warehouse/order :warehouse/parcel]})

(def Carrier
  '{:lexicon/actor :carrier
    :doc "Carries shipped orders and reports them delivered."
    :sees [:customer/order]
    :assumes {:order/delivered {:doc "It reports an order delivered only when it was shipped."
                                :holds [[?o :order/status :shipped]]}}})

(def the-whole-way
  '{:lexicon/scenario "an order is placed, packed, shipped and delivered"
    :steps [[:order/open {:o 1 :city "Lyon"}]
            [:order/place {:o 1} :refused :empty]
            [:line/add {:l 1 :o 1 :quantity 2}]
            [:order/place {:o 1}]
            [:parcel/pack {:os #{1}}]
            [:order/ship {:o 1}]
            [:order/delivered {:o 1}]]
    :then [[[1 :order/status :delivered]] [[1 :order/shipped-to "Lyon"]] [[?p :parcel/orders 1]]]})

(def too-late
  '{:lexicon/scenario "a placed order not shipped in time is cancelled and refunded"
    :steps [[:order/open {:o 1 :city "Ghent"}]
            [:line/add {:l 1 :o 1 :quantity 1}]
            [:order/place {:o 1}]
            [:parcel/pack {:os #{1}}]
            [:time/passes {:by 40}]
            [:order/ship {:o 1} :refused :not-placed]]
    :then [[[1 :order/status :cancelled]] [[1 :order/refund :owed]] [[1 :line/status :void]]
           [(not [?p :parcel/id _])]]})

(def decl
  {:behaviour [OrderLife LineLife ParcelLife]
   :actors [Customer Warehouse Carrier]
   :scenarios [the-whole-way too-late]
   :views views
   :clock :clock/now})

(def domain (lexicon/domain shop decl))

(def time-decl {:id "clock" :steps [10 40]})

;; ── the system: decide and evolve over plain maps ───────────────────────────

(def empty-state {:now 0 :orders {} :lines {} :parcels {} :next-parcel 1})

(defn- lines-of [state o] (filter #(= o (:order (val %))) (:lines state)))
(defn- live-lines [state o] (filter #(= :live (:status (val %))) (lines-of state o)))
(defn- packed? [state o] (some #(contains? (:orders %) o) (vals (:parcels state))))

(defn- refuse [reason] {:refused {:reason reason}})

(defn decide
  [mutants state {:keys [type order line orders] :as cmd}]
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
      :place (let [open? #(= :open status)
                   lined? #(or (mutants :place-empty) (seq (live-lines state order)))]
               (if (mutants :place-checks-lines-first)
                 (cond (not (lined?)) (refuse :empty) (not (open?)) (refuse :not-open)
                       :else {:events [{:event :placed :order order :ship-by (+ (:now state) 30)}]})
                 (cond (not (open?)) (refuse :not-open) (not (lined?)) (refuse :empty)
                       :else {:events [{:event :placed :order order :ship-by (+ (:now state) 30)}]})))
      :pack (cond (empty? orders) (refuse :empty-parcel)
                  (some #(not= :placed (get-in state [:orders % :status])) orders) (refuse :order-not-placed)
                  (and (not (mutants :double-pack)) (some #(packed? state %) orders)) (refuse :order-packed)
                  :else {:events [{:event :packed :parcel (:next-parcel state) :orders (set orders)}]})
      :ship (cond (not (or (= :placed status) (and (mutants :ship-unplaced) (= :open status)))) (refuse :not-placed)
                  (and (= :placed status) (not (packed? state order))) (refuse :not-packed)
                  :else {:events [{:event :shipped :order order}]})
      :cancel (if (#{:open :placed} status)
                {:events [{:event :cancelled :order order :refund? (= :placed status)}]}
                (refuse :not-cancellable))
      :delivered (if status
                   {:events [{:event :delivered :order order}]}
                   (refuse :no-such-order))
      :tick (let [now (+ (:now state) (:by cmd))
                  late (when-not (mutants :ignores-deadlines)
                         (for [[o {:keys [status ship-by]}] (sort-by key (:orders state))
                               :when (and (= :placed status) (< (:now state) ship-by) (<= ship-by now))]
                           o))]
              {:events (into [{:event :ticked :now now}]
                             (for [o late] {:event :cancelled :order o :refund? true}))}))))

(defn evolve
  [mutants state {:keys [event order line] :as e}]
  (case event
    :opened (assoc-in state [:orders order] {:status :open :city (:city e)})
    :line-added (assoc-in state [:lines line] {:order order :quantity (:quantity e) :status :live})
    :bumped (update-in state [:lines line :quantity] + (if (mutants :bump-twice) 2 1))
    :placed (update-in state [:orders order] assoc :status :placed :ship-by (:ship-by e))
    :packed (-> state
                (assoc-in [:parcels (:parcel e)] {:orders (:orders e)})
                (update :next-parcel inc))
    :shipped (cond-> (update-in state [:orders order] #(assoc % :status :shipped :shipped-to (:city %)))
               (mutants :ship-voids-lines)
               (update :lines #(into {} (map (fn [[id l]] [id (cond-> l (= order (:order l)) (assoc :status :void))])) %)))
    :cancelled (let [s (cond-> (assoc-in state [:orders order :status] :cancelled)
                         (:refund? e) (assoc-in [:orders order :refund] :owed)
                         (not (mutants :cancel-keeps-lines))
                         (update :lines #(into {} (map (fn [[id l]] [id (cond-> l (= order (:order l)) (assoc :status :void))])) %)))
                     s (update s :parcels #(into {} (map (fn [[id p]] [id (update p :orders disj order)])) %))]
                 (update s :parcels #(into {} (remove (comp empty? :orders val)) %)))
    :delivered (assoc-in state [:orders order :status] :delivered)
    :ticked (assoc state :now (:now e))))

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
          :too-many-lines)
        (for [[o _] (:orders state)
              :when (< 1 (count (filter #(contains? (:orders %) o) (vals (:parcels state)))))]
          :order-in-two-parcels)
        (when (and (mutants :cries-wolf) (some #(= :cancelled (:status %)) (vals (:orders state))))
          [:cancelled-order-seen]))))

;; ── the adapter ─────────────────────────────────────────────────────────────

(defn project
  "The shop's state in the vocabulary's words."
  [state]
  {:clock {"clock" {:clock/id "clock" :clock/now (:now state)}}
   :order (into {} (for [[id {:keys [status city shipped-to ship-by refund]}] (:orders state)]
                     [id (cond-> {:order/id id :order/status status :order/address {:address/city city}}
                           shipped-to (assoc :order/shipped-to shipped-to)
                           ship-by (assoc :order/ship-by ship-by)
                           refund (assoc :order/refund refund))]))
   :line (into {} (for [[id {:keys [order quantity status]}] (:lines state)]
                    [id {:line/id id :line/order order :line/quantity quantity :line/status status}]))
   :parcel (into {} (for [[id {:keys [orders]}] (:parcels state)]
                      [id {:parcel/id id :parcel/orders orders}]))})

(defn enact
  [{:keys [name]} input _state]
  (case name
    :order/open {:type :open :order (:o input) :city (:city input)}
    :line/add {:type :add-line :line (:l input) :order (:o input) :quantity (:quantity input)}
    :line/bump {:type :bump :line (:l input)}
    :parcel/pack {:type :pack :orders (:os input)}
    :time/passes {:type :tick :by (:by input)}
    (:order/place :order/ship :order/cancel :order/delivered)
    {:type (keyword (clojure.core/name name)) :order (:o input)}))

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
                            (assoc-in [:orders (:order cmd) :note] :sloppy))
                   :admitted? true :events events}))))
    :project project
    :enact enact
    :consistent? (fn [state events] (= state (fold mutants events)))
    :violations (partial violations mutants)}))

(def weights
  "A line is added and an order placed more often than one is cancelled, so
   orders live long enough to be packed and shipped."
  {:line/add 4 :order/place 4 :parcel/pack 3 :order/ship 3 :order/cancel 1 :time/passes 2})

(defn domain-with
  "The shop's domain with `f` applied to its declarations."
  [f]
  (lexicon/domain shop (f decl)))

(defn spec
  "The shop's spec, with `mutants` planted."
  ([] (spec #{}))
  ([mutants]
   {:domain (cond
              ;; the declarations share the system's defect: an order may be placed empty
              (mutants :place-empty)
              (domain-with #(assoc-in % [:behaviour 0 :lexicon/requirements 2 :holds] []))
              ;; the declarations alone are wrong: an order is opened already placed
              (mutants :declared-open-as-placed)
              (domain-with #(assoc-in % [:behaviour 0 :lexicon/actions 0 :effects 0 3 :order/status] :placed))
              :else domain)
    :adapter (adapter mutants)
    :time time-decl
    :weights weights}))
