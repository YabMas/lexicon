(ns lexicon.value-shapes-test
  "Value shapes, id-less maps whose keys are vocabulary attributes, and the
   vocabulary and a view read back as plain data (`describe`,
   `describe-view`), pinned against the docstrings of `lexicon.core` over
   the toy vocabulary's lending desk. The last tests hold what the
   store-facing layer does with a value shape."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [lexicon.changes :as changes]
   [lexicon.codecs :as codecs]
   [lexicon.conditions :as conditions]
   [lexicon.core :as sut]
   [lexicon.guards :as guards]
   [lexicon.toy :refer [Address Author Book Library Patron Shelf desk thrown vocab]]
   [malli.core :as m]))

(def ^:private at (java.time.Instant/parse "2026-11-17T10:00:00Z"))

(deftest value-shape-test
  (testing "a value shape is in the vocabulary, apart from the entities"
    (is (= #{:address :loan} (set (keys (sut/value-shapes desk)))))
    (is (= #{:library :author :shelf :book :patron} (set (keys (sut/entities desk)))))
    (is (= {} (sut/value-shapes vocab))))
  (testing "it is described as an entity is, with no id"
    (let [loan (sut/shape-named desk :loan)]
      (is (= :loan (:name loan)))
      (is (not (contains? loan :id)))
      (is (= [:loan/book :loan/patron :loan/event :loan/at :loan/note :loan/back?] (:order loan)))))
  (testing "shape-named finds an entity too; entity-named finds entities only"
    (is (= :book/id (:id (sut/shape-named desk :book))))
    (is (= {:entity :loan} (ex-data (thrown #(sut/entity-named desk :loan)))))
    (is (= {:entity :nope} (ex-data (thrown #(sut/shape-named desk :nope))))))
  (testing "its keys are attributes of the vocabulary"
    (is (= :value (:kind (sut/attribute-of desk :address/city))))
    (is (= {:kind :reference :to :book :parent? false :nullable? false}
           (select-keys (sut/attribute-of desk :loan/book) [:kind :to :parent? :nullable?])))
    (is (= [:loan/event] (:derived (sut/attribute-of desk :loan/back?)))))
  (testing "it reaches an entity through its one reference to it"
    (is (= :loan/book (:key (sut/reach desk :loan :book/title))))))

(deftest embedding-test
  (testing "an attribute whose schema nests a value shape embeds it"
    (is (= [:address] (:embeds (sut/attribute-of desk :patron/address))))
    (testing "at any depth of the schema"
      (is (= [:address] (:embeds (sut/attribute-of desk :patron/previous))))))
  (testing "an attribute that nests none carries no :embeds"
    (is (not (contains? (sut/attribute-of desk :patron/name) :embeds))))
  (testing "a value shape may embed another"
    (let [Point [:map {:lexicon/value true} [:point/x :int] [:point/y :int]]
          Line [:map {:lexicon/value true} [:line/from Point] [:line/to [:maybe Point]]]
          v (sut/vocabulary [Point Line])]
      (is (= [:point] (:embeds (sut/attribute-of v :line/from))))
      (is (= [:point] (:embeds (sut/attribute-of v :line/to))))))
  (testing "refuses"
    (testing "embedding a value shape the vocabulary lacks"
      (is (= {:key :patron/address :value :address}
             (ex-data (thrown #(sut/vocabulary [Patron]))))))
    (testing "embedding one that is not, form for form, the one declared"
      (let [Other [:map {:lexicon/value true} [:address/city :string]]]
        (is (= {:key :patron/home :value :address}
               (ex-data (thrown #(sut/vocabulary [Address [:map [:patron/id :int] [:patron/home Other]]])))))))))

(deftest value-shape-refusals-test
  (testing "refuses"
    (testing "a map with no id key that is not marked"
      (let [e (thrown #(sut/vocabulary [[:map [:address/city :string]]]))]
        (is (= {:ids []} (ex-data e)))
        (is (str/includes? (ex-message e) ":lexicon/value"))))
    (testing "a marker that is not true"
      (is (some? (thrown #(sut/vocabulary [[:map {:lexicon/value :address} [:address/city :string]]]))))
      (is (some? (thrown #(sut/vocabulary [[:map {:lexicon/value false} [:address/id :int]]])))))
    (testing "a value shape with an id key"
      (is (= {:value :address :keys [:address/id]}
             (ex-data (thrown #(sut/vocabulary [[:map {:lexicon/value true} [:address/id :int] [:address/city :string]]]))))))
    (testing "a value shape with no key, an unqualified key, or keys in two namespaces"
      (is (some? (thrown #(sut/vocabulary [[:map {:lexicon/value true}]]))))
      (is (some? (thrown #(sut/vocabulary [[:map {:lexicon/value true} [:city :string]]]))))
      (is (= {:value :address :keys [:place/city]}
             (ex-data (thrown #(sut/vocabulary [[:map {:lexicon/value true}
                                                 [:address/street :string] [:place/city :string]]]))))))
    (testing "a value shape with a parent reference"
      (is (= {:value :loan :keys [:loan/book]}
             (ex-data (thrown #(sut/vocabulary [Library Author Shelf Book
                                                [:map {:lexicon/value true}
                                                 [:loan/book {:lexicon/ref :book :lexicon/parent true} :int]]]))))))
    (testing "a value shape with a relation"
      (is (= {:value :address :keys [:address/patrons]}
             (ex-data (thrown #(sut/vocabulary [[:map {:lexicon/value true}
                                                 [:address/city :string]
                                                 [:address/patrons {:lexicon/many :patron/address :optional true}
                                                  [:* :int]]]]))))))
    (testing "a derived value naming a key the value shape lacks"
      (is (= {:key :address/long? :from :address/nope}
             (ex-data (thrown #(sut/vocabulary [[:map {:lexicon/value true}
                                                 [:address/long? {:lexicon/derived [:address/nope]} :boolean]]]))))))
    (testing "a reference to a value shape: it has no identity to refer to"
      (is (= {:key :patron/address :to :address}
             (ex-data (thrown #(sut/vocabulary [Address [:map [:patron/id :int]
                                                         [:patron/address {:lexicon/ref :address} :int]]]))))))
    (testing "a relation joining on a value shape's reference"
      (is (= {:key :book/loans :join :loan/book}
             (ex-data (thrown #(sut/vocabulary [[:map [:book/id :int]
                                                 [:book/loans {:lexicon/many :loan/book :optional true} [:* :int]]]
                                                [:map {:lexicon/value true}
                                                 [:loan/book {:lexicon/ref :book} :int]]]))))))
    (testing "a name declared as an entity and as a value shape"
      (is (= {:entity :address}
             (ex-data (thrown #(sut/vocabulary [Address [:map [:address/id :int]]]))))))))

(deftest value-shape-view-test
  (testing "a view is rooted at a value shape as at an entity"
    (let [v (sut/view desk [:loan/event :loan/at])]
      (is (= :loan (sut/root-of v)))
      (is (= [{:key :loan/event :kind :own} {:key :loan/at :kind :own}] (sut/items-of v)))
      (is (m/validate v {:loan/event :out :loan/at at}))
      (is (not (m/validate v {:loan/event :lost :loan/at at})))))
  (testing "it reads another entity's attribute through its reference"
    (is (= [{:key :loan/event :kind :own} {:key :book/title :kind :path :via :loan/book}]
           (sut/items-of (sut/view desk [:loan/event :book/title])))))
  (testing "it nests a reference to an entity"
    (let [v (sut/view desk [:loan/event {:loan/patron [:patron/name]}])]
      (is (m/validate v {:loan/event :back :loan/patron {:patron/name "Ada"}}))))
  (testing "another view of the same value shape is spliced in"
    (let [base (sut/view desk [:loan/event])]
      (is (= [:loan/event :loan/at] (mapv :key (sut/items-of (sut/view desk [base :loan/at])))))))
  (testing "an attribute embedding a value shape is selected whole"
    (let [v (sut/view desk [:patron/name :patron/address])]
      (is (m/validate v {:patron/name "Ada" :patron/address {:address/street "1 Elm" :address/city "Delft"}}))
      (is (not (m/validate v {:patron/name "Ada" :patron/address {:address/city "Delft"}})))))
  (testing "refuses"
    (testing "a value shape's attribute read from the entity embedding it"
      (is (= {:entity :patron :key :address/city}
             (ex-data (thrown #(sut/view desk [:patron/name :address/city]))))))
    (testing "nesting into the attribute embedding it"
      (is (some? (thrown #(sut/view desk [{:patron/address [:address/city]}])))))))

(deftest graph-leaves-value-shapes-out-test
  (let [g (sut/graph desk)]
    (is (= #{:library :author :shelf :book :patron} (set (keys (:entities g)))))
    (is (= #{:shelf :book} (set (map :entity (:edges g)))))))

(deftest describe-test
  (let [d (sut/describe desk)]
    (testing "names every entity with its id and parent, and every value shape"
      (is (= #{:library :author :shelf :book :patron} (set (keys (:entities d)))))
      (is (= #{:address :loan} (set (keys (:values d)))))
      (is (= {:id :book/id :parent :shelf} (select-keys (get-in d [:entities :book]) [:id :parent])))
      (is (= {:id :library/id :parent nil} (select-keys (get-in d [:entities :library]) [:id :parent]))))
    (testing "gives each attribute its kind, in declared order"
      (is (= [{:key :shelf/id :kind :stored :optional? false :schema :int}
              {:key :shelf/label :kind :stored :optional? false :schema :string}
              {:key :shelf/library :kind :ref :to :library :parent? true :nullable? false
               :optional? false :schema :int}
              {:key :shelf/curator :kind :ref :to :author :parent? false :nullable? true
               :optional? false :schema [:maybe :int]}
              {:key :shelf/books :kind :many :to :book :join :book/shelf :min 0 :max nil
               :schema [:* :int]}]
             (get-in d [:entities :shelf :attributes])))
      (is (= {:key :book/long? :kind :derived :from [:book/title] :optional? false :schema :boolean}
             (last (get-in d [:entities :book :attributes])))))
    (testing "describes a value shape's attributes the same way"
      (is (= {:attributes [{:key :address/street :kind :stored :optional? false :schema :string}
                           {:key :address/city :kind :stored :optional? false :schema :string}]}
             (get-in d [:values :address])))
      (is (= [:ref :ref :stored :stored :stored :derived]
             (mapv :kind (get-in d [:values :loan :attributes])))))
    (testing "says which value shapes an attribute embeds"
      (is (= [[:address] [:address]]
             (keep :embeds (get-in d [:entities :patron :attributes])))))
    (testing "carries :kinds where an attribute has them"
      (let [v (sut/vocabulary [[:map [:member/id :int]
                                [:member/role {:lexicon/kinds {:chair {:label "Chair"}}} [:enum :chair]]]])]
        (is (= {:chair {:label "Chair"}}
               (:kinds (second (get-in (sut/describe v) [:entities :member :attributes])))))))
    (testing "is plain data: it prints and reads back as EDN"
      (is (= d (edn/read-string (pr-str d)))))))

(deftest describe-view-test
  (let [v (sut/view desk [:book/title :shelf/label
                          {:book/author [:author/name]}
                          {:book/shelf [:shelf/label :library/name
                                        {'(:shelf/books {:limit 3}) [:book/genre]}]}
                          (list ::recent? {:holds [:= :book/genre :novel]})])
        d (sut/describe-view v)]
    (testing "names the root"
      (is (= :book (:root d))))
    (testing "lists every attribute selected, at any depth, once and in order"
      (is (= [:book/title :shelf/label :book/author :author/name :book/shelf :library/name
              :shelf/books :book/genre]
             (:attributes d))))
    (testing "lists the references read through without being selected"
      (is (= [:book/shelf :shelf/library] (:crossed d))))
    (testing "lists the root, then the entities reached"
      (is (= [:book :shelf :author :library] (:entities d))))
    (testing "carries the selection tree"
      (is (= (sut/items-of v) (:items d))))
    (testing "is plain data"
      (is (= d (edn/read-string (pr-str d))))))
  (testing "a view of a value shape"
    (is (= {:root :loan :attributes [:loan/event :patron/name] :crossed [:loan/patron] :entities [:loan :patron]}
           (dissoc (sut/describe-view (sut/view desk [:loan/event :patron/name])) :items)))))

;; -----------------------------------------------------------------------------
;; The store-facing layer over a value shape
;; -----------------------------------------------------------------------------

(deftest value-shape-conditions-test
  (let [c (conditions/normalize desk :loan [:and [:= :loan/event :out] [:= :book/genre :poetry]])]
    (testing "a condition is normalized over a value shape as over an entity"
      (is (= [:and [:= :loan/event :out] [:some :loan/book [:= :book/genre :poetry]]] c)))
    (testing "what it reads has no id of the value shape, which has none"
      (is (= [:loan/event {:loan/book [:book/id :book/genre]}] (conditions/reads desk :loan c))))
    (testing "it holds of a value"
      (is (true? (conditions/holds? desk :loan c
                                    {:loan/event :out :loan/book {:book/id 1 :book/genre :poetry}} {})))
      (is (false? (conditions/holds? desk :loan c
                                     {:loan/event :back :loan/book {:book/id 1 :book/genre :poetry}} {}))))))

(deftest value-shape-store-facing-refusals-test
  (testing "a change is to an entity"
    (is (= {:entity :loan} (ex-data (thrown #(changes/change desk [:loan/note]))))))
  (testing "a guard guards an entity"
    (is (= {:entity :loan} (ex-data (thrown #(guards/check desk {:loan {:criteria true}} #{:view})))))))

(deftest value-shape-decoder-test
  (testing "a plain value of a value shape's view decodes and is checked as any view's"
    (let [decode (codecs/decoder (sut/view desk [:loan/event :loan/at]))]
      (is (= {:loan/event :out :loan/at at} (decode {:loan/event "out" :loan/at at})))
      (is (= :loan (:entity (ex-data (thrown #(decode {:loan/event "lost" :loan/at at})))))))))
