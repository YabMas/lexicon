(ns lexicon.guards-test
  "`lexicon.guards` pinned against its docstrings over the
   toy vocabulary: where a plan decides each guard, what it decides there,
   and how a value's decisions read as refusals. Pure: no database, so a
   decision's value is written into the test's value by hand."
  (:require
   [lexicon.core :as lexicon]
   [lexicon.conditions :as conditions]
   [lexicon.guards :as sut]
   [lexicon.toy :refer [Book Library Shelf thrown view vocab]]
   [clojure.set :as set]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

(def ^:private open-library [:in :library/id #{1}])
(def ^:private open-author [:in :author/id #{7}])

(def ^:private contained
  "The shelf and the book stated as their container's."
  {:shelf {:contained true} :book {:contained true}})

(def ^:private guards
  (merge contained
         {:library {:criteria open-library}
          :author {:criteria open-author}}))

(defn- item-named [items k] (some #(when (= k (:key %)) %) items))

(defn- decided
  "Action -> the condition plan `p` decides at value path `node` (`:via`
   the reference a path check is across), read off its view."
  ([p node] (decided p node nil))
  ([p node via]
   (when-let [{:keys [decides]} (some #(when (and (= node (:node %)) (= via (:via %))) %) (:checks p))]
     (let [items (reduce (fn [items k] (if (= :* k) items (:items (item-named items k))))
                         (lexicon/items-of (:view p))
                         node)]
       (update-vals decides #(:criteria (item-named items %)))))))

(defn- with
  "`value` with every decision plan `p` reads at `node` set to `x`."
  [value p node x]
  (let [{:keys [decides]} (some #(when (= node (:node %)) %) (:checks p))
        set-all (fn [m] (reduce #(assoc %1 %2 x) m (vals decides)))]
    (if (some #{:*} node)
      (let [[before after] (split-with #(not= :* %) node)]
        (update-in value (vec before) (fn [xs] (mapv #(if (seq (rest after)) (update-in % (vec (rest after)) set-all) (set-all %)) xs))))
      (if (seq node) (update-in value node set-all) (set-all value)))))

(deftest fold-test
  (testing "fold evaluates what the parameters it is given decide, in every condition"
    (is (= {:library {:criteria {:read [:or true [:= :library/id [:param :home]]]}}
            :author {:criteria false}}
           (sut/fold {:library {:criteria {:read [:or [:= [:param :role] "admin"] [:= :library/id [:param :home]]]}}
                      :author {:criteria [:= [:param :role] "staff"]}}
                     {:role "admin"})))))

(deftest union-test
  (testing "an entity one part names keeps its guard"
    (is (= guards (sut/union contained {:library {:criteria open-library}} {:author {:criteria open-author}}))))
  (testing "an entity several parts name admits whoever any admits"
    (is (= {:library {:criteria [:or open-library [:= :library/name "City"]]}}
           (sut/union {:library {:criteria open-library}}
                      {:library {:criteria [:= :library/name "City"]}}))))
  (testing "an entity stated as contained takes criteria from no part"
    (is (= {:shelf {:contained true}} (sut/union {:shelf {:contained true}} {:shelf {:contained true}})))
    (is (= {:entity :shelf}
           (ex-data (thrown #(sut/union {:shelf {:contained true}} {:shelf {:criteria open-library}}))))))
  (testing "per action, each action by the arms the parts give it"
    (is (= {:library {:criteria {:read [:or open-library true] :write [:= :library/name "x"]}}}
           (sut/union {:library {:criteria {:read open-library :write [:= :library/name "x"]}}}
                      {:library {:criteria {:read true}}}))))
  (testing "the joined rule is the parts' rules, either admitting"
    (let [g (sut/union {:library {:criteria open-library}} {:library {:criteria [:= :library/name "City"]}})]
      (is (= [:or [:= :library/name "City"] [:in :library/id #{1}]] (sut/admits vocab g :read :library)))))
  (testing "parts stating one entity's criteria unlike are refused"
    (is (= {:entity :library}
           (ex-data (thrown #(sut/union {:library {:criteria open-library}}
                                        {:library {:criteria {:read open-library}}})))))))

(deftest check-test
  (testing "sound guards are returned as they are"
    (is (= guards (sut/check vocab guards #{:read})))
    (let [per-action (assoc guards :library {:criteria {:read open-library :write false}})]
      (is (= per-action (sut/check vocab per-action #{:read :write})))))
  (testing "refuses, naming the entity"
    (is (some? (thrown #(sut/check vocab {:magazine {:criteria true}} #{:read})))
        "an entity the vocabulary lacks")
    (is (= {:entity :library :keys [:criteria :upward]}
           (ex-data (thrown #(sut/check vocab {:library {:criteria true :upward #{}}} #{:read}))))
        "a guard saying more than criteria or contained")
    (is (some? (thrown #(sut/check vocab {:library {}} #{:read}))) "a guard saying nothing")
    (is (= {:entity :book}
           (ex-data (thrown #(sut/check vocab {:library {:criteria true} :book {:contained true}} #{:read}))))
        "an entity contained in one no guard decides")
    (is (= {:library {:criteria {:read true}}} (sut/check vocab {:library {:criteria {:read true}}} #{:read :write}))
        "an entity has the actions its guard states")
    (is (= {:entity :library :stated #{:raed} :actions #{:read :write}}
           (ex-data (thrown #(sut/check vocab {:library {:criteria {:raed true}}} #{:read :write}))))
        "criteria stated for an action outside the set")
    (is (some? (thrown #(sut/check vocab {:library {:criteria {}}} #{:read}))) "criteria stating no action")
    (is (some? (thrown #(sut/check vocab {:library {:criteria [:= :library/nam "x"]}} #{:read})))
        "a condition naming an attribute the entity lacks")
    (is (some? (thrown #(sut/check vocab {:library {:criteria [:= [:param :role] "x"]}} #{:read})))
        "a condition still testing a parameter: guards are checked folded")))

(deftest guard-of-test
  (testing "an entity stated as contained is decided by its container, through the parent references to it"
    (is (= [:library [:book/shelf :shelf/library]] (sut/guard-of vocab guards :book))))
  (testing "an entity with criteria is decided by itself, with no hops"
    (is (= [:library []] (sut/guard-of vocab guards :library))))
  (testing "an entity the guards do not name is not guarded, whatever contains it"
    (is (nil? (sut/guard-of vocab {:library {:criteria open-library}} :book)))
    (is (nil? (sut/guard-of vocab {:library {:criteria open-library} :book {:contained true}} :book))
        "nor one contained in something they do not name"))
  (testing "an entity with criteria inside a guarded container is decided by its own"
    (is (= [:shelf []] (sut/guard-of vocab (assoc guards :shelf {:criteria [:in :shelf/id #{10}]}) :shelf))))
  (testing "stating as contained what nothing contains is refused"
    (is (= {:entity :library} (ex-data (thrown #(sut/guard-of vocab {:library {:contained true}} :library)))))))

(deftest admits-test
  (testing "admits is the guard's rule, lifted along the containment"
    (is (= [:in :library/id #{1}] (sut/admits vocab guards :read :library)))
    (is (= [:some :book/shelf [:some :shelf/library [:in :library/id #{1}]]]
           (sut/admits vocab guards :read :book)))
    (is (some? (thrown #(sut/admits vocab {:author {:criteria open-author}} :read :book)))))
  (testing "a rule given per action is that action's"
    (is (= [:= :library/name "x"]
           (sut/admits vocab {:library {:criteria {:read open-library :write [:= :library/name "x"]}}} :write :library)))
    (is (some? (thrown #(sut/admits vocab {:library {:criteria {:read open-library}}} :write :library))))))

(deftest positions-test
  (testing "a creation is decided on the container it is created in"
    (is (= [[:shelf 10]] (sut/positions vocab guards {:create :book :parent 10}))))
  (testing "a change is decided on the instance changed"
    (is (= [[:book 1]] (sut/positions vocab guards {:change :book :id 1}))))
  (testing "a move is decided on the instance and on the container it is put in"
    (is (= [[:book 1] [:shelf 11]] (sut/positions vocab guards {:move :book :id 1 :parent 11}))))
  (testing "creating what nothing contains is no guard's to decide"
    (is (= :library (:entity (ex-data (thrown #(sut/positions vocab guards {:create :library :parent 1})))))))
  (testing "a write of an entity no guard covers is nobody's, whatever contains it"
    (is (= :book (:entity (ex-data (thrown #(sut/positions vocab {:library {:criteria open-library} :shelf {:contained true}}
                                                           {:create :book :parent 10})))))))
  (testing "anything but exactly one of the three shapes is refused"
    (is (some? (thrown #(sut/positions vocab guards {:read :book :id 1}))))
    (is (some? (thrown #(sut/positions vocab guards {:change :book :id 1 :parent 11}))) "a change naming a container")
    (is (some? (thrown #(sut/positions vocab guards {:move :book :change :book :id 1 :parent 11}))))
    (is (some? (thrown #(sut/positions vocab guards {:move :book :id 1 :parent nil}))))))

(deftest plan-root-test
  (let [v (view [:book/id :book/title])
        p (sut/plan vocab guards :read v)]
    (testing "reads the view with one decision at the root: the guard's rule, lifted to it"
      (is (lexicon/view? (:view p)))
      (is (= :book (lexicon/root-of (:view p))))
      (is (= {:read [:some :book/shelf [:some :shelf/library [:in :library/id #{1}]]]} (decided p [])))
      (is (= [:book/id :book/title] (take 2 (map :key (lexicon/items-of (:view p)))))))
    (let [value (fn [ok?] (with {:book/id 1 :book/title "Dune"} p [] ok?))]
      (testing "reads values valid against the plan's view"
        (is (m/validate (:view p) (value true))))
      (testing "admits where the decision holds, refuses at the root where it does not"
        (is (= {:read nil} (sut/refusals p (value true))))
        (is (= {:read {:entity :book :guard :library :action :read :path []
                       :rule [:some :book/shelf [:some :shelf/library open-library]]}}
               (sut/refusals p (value false)))
            "with the rule that did not hold, the reader a parameter and no fact of the instance"))
      (testing "a decision the value lacks is a refusal"
        (is (some? (:read (sut/refusals p {:book/id 1 :book/title "Dune"})))))
      (testing "shows exactly the original view's keys"
        (is (= {:book/id 1 :book/title "Dune"} (sut/shown p (value true))))))))

(deftest plan-parameters-test
  (testing "a rule naming the reader by parameter plans the same view whatever the reader"
    (let [g {:library {:criteria [:= :library/id [:param :home]]}}]
      (is (= (m/form (:view (sut/plan vocab g :read (view [:library/name]))))
             (m/form (:view (sut/plan vocab g :read (view [:library/name])))))))))

(deftest plan-several-actions-test
  (testing "one read decides every action asked, one decision each"
    (let [g (merge contained
                   {:library {:criteria {:read [:in :library/id #{1 2}]
                                         :write [:and [:in :library/id #{1}] [:= :library/name "Open"]]}}})
          p (sut/plan vocab g [:read :write] (view [:shelf/label]))]
      (is (= {:read [:some :shelf/library [:in :library/id #{1 2}]]
              :write [:some :shelf/library [:and [:= :library/name "Open"] [:in :library/id #{1}]]]}
             (decided p [])))
      (let [[r w] (map (:decides (first (:checks p))) [:read :write])]
        (is (= {:read nil :write {:entity :shelf :guard :library :action :write :path []
                                  :rule [:some :shelf/library [:and [:= :library/name "Open"] [:in :library/id #{1}]]]}}
               (sut/refusals p {:shelf/label "A" r true w false})))))))

(deftest plan-down-the-containment-test
  (testing "a relation down the containment decides nothing more"
    (let [p (sut/plan vocab guards :read (view [:shelf/label {:shelf/books [:book/title]}]))]
      (is (= 1 (count (:checks p))))
      (is (= [{:key :book/title :kind :own}] (:items (item-named (lexicon/items-of (:view p)) :shelf/books))))
      (is (= {:shelf/label "A" :shelf/books [{:book/title "x"}]}
             (sut/shown p (with {:shelf/label "A" :shelf/books [{:book/title "x"}]} p [] true)))))))

(deftest plan-across-test
  (testing "a reference across the containment decides the target's guard at the reference"
    (let [p (sut/plan vocab guards :read (view [:book/title {:book/author [:author/name]}]))
          value (fn [root author] (-> {:book/title "Dune" :book/author {:author/name "Frank"}}
                                      (with p [] root)
                                      (with p [:book/author] author)))]
      (is (= {:read open-author} (decided p [:book/author])))
      (is (= {:read nil} (sut/refusals p (value true true))))
      (is (= {:entity :author :guard :author :action :read :path [:book/author] :rule open-author}
             (:read (sut/refusals p (value true false)))))
      (testing "the root first"
        (is (= [] (:path (:read (sut/refusals p (value false false)))))))
      (is (= {:book/title "Dune" :book/author {:author/name "Frank"}} (sut/shown p (value true true))))))
  (testing "a nil reference across has nothing to decide"
    (let [p (sut/plan vocab guards :read (view [:shelf/label {:shelf/curator [:author/name]}]))]
      (is (= {:read nil} (sut/refusals p (with {:shelf/label "A" :shelf/curator nil} p [] true)))))))

(deftest plan-path-across-test
  (testing "a path across is decided on the row it is read from, across the reference"
    (let [p (sut/plan vocab guards :read (view [:shelf/label :author/name]))]
      (is (= {:read [:or [:= :shelf/curator nil] [:some :shelf/curator open-author]]}
             (decided p [] :shelf/curator)))
      (let [k (get-in (some #(when (:via %) %) (:checks p)) [:decides :read])]
        (is (= {:entity :author :guard :author :action :read :path [:shelf/curator]
                :rule [:or [:= :shelf/curator nil] [:some :shelf/curator open-author]]}
               (:read (sut/refusals p (assoc (with {:shelf/label "A" :author/name "x"} p [] true) k false)))))))))

(def ^:private ReadingAuthor
  [:map
   [:author/id :int]
   [:author/name :string]
   [:author/books {:lexicon/many :book/author :optional true} [:* :int]]])

(def ^:private reading-vocab (lexicon/vocabulary [Library ReadingAuthor Shelf Book]))

(deftest plan-nested-across-test
  (testing "a reference across, inside a relation, decides each element by the target's rule"
    (let [v (view [:shelf/label {:shelf/books [:book/title {:book/author [:author/name]}]}])
          p (sut/plan vocab guards :read v)
          value (-> {:shelf/label "A" :shelf/books [{:book/title "t" :book/author {:author/name "x"}}]}
                    (with p [] true)
                    (with p [:shelf/books :* :book/author] false))]
      (is (= {:read open-author} (decided p [:shelf/books :* :book/author])))
      (is (= [:shelf/books 0 :book/author] (:path (:read (sut/refusals p value))))))))

(deftest plan-relation-across-test
  (testing "a relation across the containment decides each element"
    (let [p (sut/plan reading-vocab guards :read (lexicon/view reading-vocab [:author/name {:author/books [:book/title]}]))
          k (get-in (some #(when (= [:author/books :*] (:node %)) %) (:checks p)) [:decides :read])
          value (fn [& oks] (with {:author/name "Frank" :author/books (mapv #(hash-map :book/title "t" k %) oks)} p [] true))]
      (is (= {:read [:some :book/shelf [:some :shelf/library open-library]]} (decided p [:author/books :*])))
      (is (= {:read nil} (sut/refusals p (value true true))))
      (is (= [:author/books 1] (:path (:read (sut/refusals p (value true false))))))
      (is (= {:read nil} (sut/refusals p (value))) "an empty relation admits")
      (is (= {:author/name "Frank" :author/books [{:book/title "t"}]} (sut/shown p (value true)))))))

(deftest plan-leaves-out-only-what-containment-implies-test
  (let [v (view [:shelf/label
                 {:shelf/library [:library/name]}
                 {:shelf/books [:book/title {:book/author [:author/name]}]}
                 :author/name])
        pruned (sut/plan vocab guards :read v)
        every (sut/plan vocab guards :read v {:decide :every})
        position (juxt :node :via)]
    (testing "deciding every position decides the root, each step and each path"
      (is (= #{[[] nil] [[:shelf/library] nil] [[:shelf/books :*] nil]
               [[:shelf/books :* :book/author] nil] [[] :shelf/curator]}
             (set (map position (:checks every))))))
    (testing "the plan leaves out exactly the steps along the containment under one guard"
      (is (= #{[[:shelf/library] nil] [[:shelf/books :*] nil]}
             (set/difference (set (map position (:checks every))) (set (map position (:checks pruned))))))
      (is (every? (fn [{:keys [edge guard from]}] (and (#{:up :down} edge) (= guard from)))
                  (remove (set (:checks pruned)) (:checks every)))))
    (testing "a step along the containment into what another guard decides is decided"
      (let [g (assoc guards :shelf {:criteria [:in :shelf/id #{10}]})
            p (sut/plan vocab g :read (view [:book/title {:book/shelf [:shelf/label {:shelf/library [:library/name]}]}]))]
        (is (= {[] :shelf [:book/shelf :shelf/library] :library}
               (into {} (map (juxt :node :guard)) (:checks p)))
            "the book is its shelf's, so the shelf repeats it; the library has its own guard")))
    (testing "a decision is read under a key its position and action give, the same in every plan"
      (is (= {:read :lexicon.decides/read} (:decides (first (:checks pruned)))))
      (is (= {:read :lexicon.decides/shelf--curator--read}
             (:decides (some #(when (:via %) %) (:checks pruned))))))))

(def ^:private folders
  "A vocabulary whose entity contains itself: a folder in a folder."
  (lexicon/vocabulary
   [[:map
     [:folder/id :int]
     [:folder/owner :int]
     [:folder/parent {:lexicon/ref :folder :lexicon/parent true} [:maybe :int]]
     [:folder/children {:lexicon/many :folder/parent :optional true} [:* :int]]]]))

(deftest an-entity-containing-itself-is-decided-at-every-step-test
  (let [g {:folder {:criteria [:= :folder/owner [:param :reader]]}}
        positions (fn [selection] (set (map :node (:checks (sut/plan folders g :read (lexicon/view folders selection))))))]
    (testing "up to the parent: the parent is another folder, with an owner of its own"
      (is (= #{[] [:folder/parent]} (positions [:folder/id {:folder/parent [:folder/id :folder/owner]}]))))
    (testing "down to the children"
      (is (= #{[] [:folder/children :*]} (positions [:folder/id {:folder/children [:folder/id]}]))))
    (testing "the plan and the plan deciding every position decide the same"
      (let [v (lexicon/view folders [:folder/id {:folder/parent [:folder/id {:folder/parent [:folder/id]}]}])]
        (is (= (set (map :node (:checks (sut/plan folders g :read v {:decide :every}))))
               (set (map :node (:checks (sut/plan folders g :read v))))))))))

(deftest decision-keys-test
  (testing "two actions of one name in two namespaces are decided under two keys"
    (let [g {:library {:criteria {:a/see true :b/see false}}}
          p (sut/plan vocab g [:a/see :b/see] (view [:library/id]))
          {:keys [decides]} (first (:checks p))]
      (is (= 2 (count (set (vals decides)))))
      (is (= {:a/see nil :b/see {:entity :library :guard :library :action :b/see :path [] :rule false}}
             (sut/refusals p {:library/id 1 (decides :a/see) true (decides :b/see) false})))))
  (testing "a view names no key of the planner's"
    (is (some? (thrown #(sut/plan vocab guards :read
                                  (view [:shelf/id :author/name '(:lexicon.decides/shelf--curator--read {:holds true})]))))))
  (testing "a plan decides at least one action, and an outcome only an action it decides"
    (is (some? (thrown #(sut/plan vocab guards [] (view [:library/id])))))
    (is (some? (thrown #(sut/outcome (sut/plan vocab guards :read (view [:library/id])) :edit {:library/id 1}))))))

(deftest contained-instance-is-admitted-with-its-container-test
  (testing "what the plan leaves out is sound: over every toy instance and rule, a book, its shelf and
            their library are admitted together or not at all"
    (let [libraries [{:library/id 1 :library/name "City"} {:library/id 2 :library/name "Closed"}]
          shelves (for [l libraries i [10 11]]
                    {:shelf/id (+ (* 100 (:library/id l)) i) :shelf/label (str i) :shelf/library l})
          books (for [s shelves i [1 2]]
                  {:book/id (+ (* 10 (:shelf/id s)) i) :book/title "t" :book/shelf s})
          rules [true false open-library [:= :library/name "City"] [:not [:= :library/name "City"]]
                 [:= :library/id [:param :home]] [:or [:= :library/name "Closed"] [:in :library/id [:param :homes]]]]
          params {:home 2 :homes #{1}}]
      (doseq [rule rules
              :let [g (merge contained {:library {:criteria rule}})
                    admitted? (fn [e x] (conditions/holds? vocab e (sut/admits vocab g :read e) x params))]
              b books
              :let [s (:book/shelf b) l (:shelf/library s)]]
        (is (= (admitted? :library l) (admitted? :shelf s) (admitted? :book b))
            (pr-str rule (:book/id b)))))))

(deftest plan-refusals-test
  (testing "plan throws, here, for an entity reached with no guard"
    (is (= {:entity :author}
           (ex-data (thrown #(sut/plan vocab (merge contained {:library {:criteria open-library}}) :read
                                       (view [:book/title {:book/author [:author/name]}]))))))
    (is (some? (thrown #(sut/plan vocab {:author {:criteria open-author}} :read (view [:book/title]))))))
  (testing "being contained in a guarded entity guards nothing until the guards state it"
    (is (= {:entity :shelf}
           (ex-data (thrown #(sut/plan vocab {:library {:criteria open-library}} :read (view [:shelf/label]))))))
    (is (= {:entity :book}
           (ex-data (thrown #(sut/plan vocab {:library {:criteria open-library} :shelf {:contained true}} :read
                                       (view [:shelf/label {:shelf/books [:book/title]}]))))))))

(deftest of-root-test
  (let [per-action (merge contained
                          {:library {:criteria {:read open-library :edit open-library}}
                           :author {:criteria {:read open-author}}})
        v (view [:book/title {:book/author [:author/name]}])]
    (testing "an action decided everywhere needs every guard reached to state it"
      (is (= {:entity :author :action :edit}
             (ex-data (thrown #(sut/plan vocab per-action [:read :edit] v))))))
    (testing "an action of the root is decided there alone"
      (let [p (sut/plan vocab per-action :read v {:of-root [:edit]})]
        (is (= [:read :edit] (:actions p)))
        (is (= #{:read :edit} (set (keys (decided p [])))))
        (is (= #{:read} (set (keys (decided p [:book/author])))))))))

(deftest outcome-test
  (let [p (sut/plan vocab guards [:read :edit] (view [:library/name]))
        value (with {:library/name "City"} p [] true)]
    (testing "missing, found with what the reader may, or refused at a path"
      (is (= {:status :missing} (sut/outcome p :read nil)))
      (is (= {:status :found :value {:library/name "City"} :may #{:read :edit}} (sut/outcome p :read value)))
      (let [{:keys [decides]} (first (:checks p))
            partly (assoc value (decides :edit) false)]
        (is (= #{:read} (:may (sut/outcome p :read partly))))
        (is (= {:status :refused :refusal {:entity :library :guard :library :action :edit :path [] :rule open-library}}
               (sut/outcome p :edit partly)))))))
