(ns lexicon.core-test
  "The vocabulary and views of `lexicon.core`, pinned against its docstrings
   over the toy vocabulary: a library holds shelves, a shelf holds books, a
   book has an author and maybe an editor. Pure: no database."
  (:require
   [lexicon.core :as sut]
   [lexicon.toy :refer [Author Book Library Shelf thrown view vocab]]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

(defn- entry-schema
  "The form of the schema of key `k` of map schema `s`."
  [s k]
  (some (fn [[ek _ v]] (when (= ek k) (m/form v))) (m/children s)))

(defn- entry-optional?
  [s k]
  (->> (m/children s)
       (filter #(= k (first %)))
       first
       second
       :optional
       boolean))

;; -----------------------------------------------------------------------------
;; Vocabulary
;; -----------------------------------------------------------------------------

(deftest vocabulary-test
  (testing "a closed graph of entities"
    (testing "indexes every entity by name with its id key"
      (is (= #{:library :author :shelf :book} (set (keys (sut/entities vocab)))))
      (is (= :book/id (:id (sut/entity-named vocab :book)))))
    (testing "describes each attribute by kind"
      (is (= :value (:kind (sut/attribute-of vocab :book/title))))
      (is (= {:kind :reference :to :shelf :parent? true :nullable? false}
             (select-keys (sut/attribute-of vocab :book/shelf) [:kind :to :parent? :nullable?])))
      (is (true? (:nullable? (sut/attribute-of vocab :book/editor))))
      (is (= {:kind :relation :join :book/shelf}
             (select-keys (sut/attribute-of vocab :shelf/books) [:kind :join])))
      (is (= [:book/title] (:derived (sut/attribute-of vocab :book/long?)))))
    (testing "answers nil for an attribute it lacks"
      (is (nil? (sut/attribute-of vocab :book/nope)))
      (is (nil? (sut/attribute-of vocab :unqualified))))
    (testing "throws for an entity it lacks"
      (is (= {:entity :magazine} (ex-data (thrown #(sut/entity-named vocab :magazine)))))))

  (testing "refuses"
    (testing "an entity declared twice"
      (is (= {:entity :author} (ex-data (thrown #(sut/vocabulary [Author Author]))))))
    (testing "a reference to an entity not in the vocabulary"
      (is (= {:key :shelf/library :to :library}
             (ex-data (thrown #(sut/vocabulary [Author Shelf Book]))))))
    (testing "a relation whose join is not a reference back to the declaring entity"
      (let [Wrong [:map
                   [:library/id :int]
                   [:library/name :string]
                   ;; :book/shelf refers to :shelf, not :library
                   [:library/books {:lexicon/many :book/shelf :optional true} [:* :int]]]]
        (is (= {:key :library/books :join :book/shelf}
               (ex-data (thrown #(sut/vocabulary [Wrong Author Shelf Book])))))))
    (testing "a relation whose join is a value, not a reference"
      (let [Wrong [:map
                   [:library/id :int]
                   [:library/name :string]
                   [:library/titles {:lexicon/many :book/title :optional true} [:* :int]]]]
        (is (= :library/titles (:key (ex-data (thrown #(sut/vocabulary [Wrong Author Shelf Book]))))))))
    (testing "a relation that is not an optional key"
      (let [Wrong [:map
                   [:shelf/id :int]
                   [:shelf/library {:lexicon/ref :library} :int]
                   [:shelf/books {:lexicon/many :book/shelf} [:* :int]]]]
        (is (= {:key :shelf/books} (ex-data (thrown #(sut/vocabulary [Library Author Wrong Book])))))))
    (testing "two relations joining on the same reference"
      (let [Twice [:map
                   [:shelf/id :int]
                   [:shelf/library {:lexicon/ref :library :lexicon/parent true} :int]
                   [:shelf/books {:lexicon/many :book/shelf :optional true} [:* :int]]
                   [:shelf/volumes {:lexicon/many :book/shelf :optional true} [:* :int]]]
            e (thrown #(sut/vocabulary [Library Author Twice Book]))]
        (is (= :book/shelf (:join (ex-data e))))
        (is (= #{:shelf/books :shelf/volumes} (set (:keys (ex-data e)))))
        (is (str/includes? (ex-message e) "both join on :book/shelf"))))
    (testing "an entity with no id key"
      (is (= {:ids []} (ex-data (thrown #(sut/vocabulary [[:map [:author/name :string]]]))))))
    (testing "an entity with two id keys"
      (is (= 2 (count (:ids (ex-data (thrown #(sut/vocabulary [[:map [:author/id :int] [:pen/id :int]]]))))))))
    (testing "an entity whose id key is unqualified"
      (is (some? (thrown #(sut/vocabulary [[:map [:id :int] [:author/name :string]]])))))
    (testing "a key outside the entity's namespace"
      (is (= {:entity :author :keys [:pen/name]}
             (ex-data (thrown #(sut/vocabulary [[:map [:author/id :int] [:pen/name :string]]]))))))
    (testing "an entity that is not a :map"
      (is (some? (thrown #(sut/vocabulary [[:or :int :string]])))))))

(deftest reach-test
  (testing "the one reference from an entity to another's attribute"
    (is (= :shelf/library (:key (sut/reach vocab :shelf :library/name)))))
  (testing "throws when no reference reaches it"
    (is (= {:entity :library :key :book/title} (ex-data (thrown #(sut/reach vocab :library :book/title))))))
  (testing "throws, naming both, when two references reach it"
    (is (= #{:book/author :book/editor}
           (set (:through (ex-data (thrown #(sut/reach vocab :book :author/name)))))))))

;; -----------------------------------------------------------------------------
;; Cardinality, kinds and the graph
;; -----------------------------------------------------------------------------

(def ^:private clubs
  "A club and its members, one relation per repetition operator, each joining
   on its own reference back to the club."
  (sut/vocabulary
   [[:map
     [:club/id :int]
     [:club/any {:lexicon/many :member/any-club :optional true} [:* :int]]
     [:club/some {:lexicon/many :member/some-club :optional true} [:+ :int]]
     [:club/maybe {:lexicon/many :member/maybe-club :optional true} [:? :int]]
     [:club/range {:lexicon/many :member/range-club :optional true} [:repeat {:min 2 :max 5} :int]]]
    [:map
     [:member/id :int]
     [:member/role {:lexicon/kinds {:chair {:label "Chair"} :guest {:label "Guest"}}} [:enum :chair :guest]]
     [:member/any-club {:lexicon/ref :club :lexicon/parent true} :int]
     [:member/some-club {:lexicon/ref :club} :int]
     [:member/maybe-club {:lexicon/ref :club} :int]
     [:member/range-club {:lexicon/ref :club} :int]]]))

(deftest relation-cardinality-test
  (testing "a relation's cardinality is its repetition operator"
    (let [card #(select-keys (get-in (sut/entity-named clubs :club) [:attrs %]) [:min :max])]
      (is (= {:min 0 :max nil} (card :club/any)))
      (is (= {:min 1 :max nil} (card :club/some)))
      (is (= {:min 0 :max 1} (card :club/maybe)))
      (is (= {:min 2 :max 5} (card :club/range)))))
  (testing "refuses a relation whose schema is no repetition"
    (let [Wrong [:map
                 [:shelf/id :int]
                 [:shelf/library {:lexicon/ref :library} :int]
                 [:shelf/books {:lexicon/many :book/shelf :optional true} [:vector :int]]]
          e (thrown #(sut/vocabulary [Library Author Wrong Book]))]
      (is (= {:key :shelf/books :form [:vector :int]} (ex-data e)))
      (is (str/includes? (ex-message e) "relation :shelf/books is no repetition")))))

(deftest value-kinds-test
  (testing "a value with :lexicon/kinds carries the map as :kinds"
    (is (= {:chair {:label "Chair"} :guest {:label "Guest"}}
           (:kinds (sut/attribute-of clubs :member/role)))))
  (testing "a value without it carries no :kinds"
    (is (not (contains? (sut/attribute-of vocab :book/title) :kinds)))))

(deftest entity-order-test
  (testing "an entity's :order is its keys as declared"
    (is (= [:book/id :book/title :book/genre :book/shelf :book/author :book/editor
            :book/published-at :book/long?]
           (:order (sut/entity-named vocab :book))))
    (is (= [:club/id :club/any :club/some :club/maybe :club/range]
           (:order (sut/entity-named clubs :club))))))

(deftest entity-refusals-test
  (testing "refuses"
    (testing "an entity with more than one parent reference"
      (let [Wrong [:map
                   [:shelf/id :int]
                   [:shelf/library {:lexicon/ref :library :lexicon/parent true} :int]
                   [:shelf/curator {:lexicon/ref :author :lexicon/parent true} :int]]]
        (is (= {:entity :shelf :keys [:shelf/library :shelf/curator]}
               (ex-data (thrown #(sut/vocabulary [Library Author Wrong])))))))
    (testing "a derived value naming a key the entity lacks"
      (is (= {:key :author/initials :from :author/nope}
             (ex-data (thrown #(sut/vocabulary [[:map [:author/id :int]
                                                 [:author/initials {:lexicon/derived [:author/nope]} :string]]]))))))
    (testing "a derived value naming another entity's key"
      (is (= {:key :author/initials :from :book/title}
             (ex-data (thrown #(sut/vocabulary [[:map [:author/id :int]
                                                 [:author/initials {:lexicon/derived [:book/title]} :string]]]))))))))

(deftest graph-test
  (let [g (sut/graph vocab)]
    (testing "maps every entity to its parent, nil for a root"
      (is (= {:library {:parent nil} :author {:parent nil}
              :shelf {:parent :library} :book {:parent :shelf}}
             (:entities g))))
    (testing "has one edge per reference, a relation joining on it attached"
      (is (= #{{:entity :shelf :key :shelf/library :refers-to :library :parent? true}
               {:entity :shelf :key :shelf/curator :refers-to :author :parent? false}
               {:entity :book :key :book/shelf :refers-to :shelf :parent? true
                :relation {:name :shelf/books :min 0 :max nil}}
               {:entity :book :key :book/author :refers-to :author :parent? false}
               {:entity :book :key :book/editor :refers-to :author :parent? false}}
             (set (:edges g))))
      (is (= 5 (count (:edges g))))))
  (let [g (sut/graph clubs)]
    (testing "carries :kinds only on an entity that has some"
      (is (= {:club {:parent nil}
              :member {:parent :club
                       :kinds {:member/role {:chair {:label "Chair"} :guest {:label "Guest"}}}}}
             (:entities g))))
    (testing "puts each relation's cardinality on the edge it joins on"
      (is (= {:member/any-club {:name :club/any :min 0 :max nil}
              :member/some-club {:name :club/some :min 1 :max nil}
              :member/maybe-club {:name :club/maybe :min 0 :max 1}
              :member/range-club {:name :club/range :min 2 :max 5}}
             (into {} (map (juxt :key :relation)) (:edges g)))))))

;; -----------------------------------------------------------------------------
;; Views
;; -----------------------------------------------------------------------------

(deftest view-own-attributes-test
  (let [v (view [:book/id :book/title [:book/genre {:optional true}]])]
    (testing "is a view rooted at the entity of its first key"
      (is (sut/view? v))
      (is (= :book (sut/root-of v))))
    (testing "selects the attributes in order, with their schemas"
      (is (= [:book/id :book/title :book/genre] (mapv first (m/children v))))
      (is (= [:enum :novel :poetry] (entry-schema v :book/genre))))
    (testing "is required unless the element says {:optional true}"
      (is (false? (entry-optional? v :book/title)))
      (is (true? (entry-optional? v :book/genre))))
    (testing "describes its items as :own"
      (is (= [{:key :book/id :kind :own} {:key :book/title :kind :own} {:key :book/genre :kind :own}]
             (sut/items-of v))))
    (testing "validates the value it describes"
      (is (m/validate v {:book/id 1 :book/title "Ulysses"}))
      (is (not (m/validate v {:book/id 1}))))))

(deftest view-root-test
  (testing "an explicit root is used instead of the first key's entity"
    (is (= :shelf (sut/root-of (sut/view vocab [:library/name] :shelf)))))
  (testing "a later element replaces an earlier one for the same key"
    (let [v (view [:book/id :book/title [:book/title {:optional true}]])]
      (is (= [:book/id :book/title] (mapv first (m/children v))))
      (is (true? (entry-optional? v :book/title))))))

(deftest view-path-test
  (testing "another entity's attribute reached through the root's one reference"
    (let [v (view [:shelf/id :library/name])]
      (testing "is a :path item via that reference"
        (is (= {:key :library/name :kind :path :via :shelf/library} (second (sut/items-of v)))))
      (testing "keeps its schema when the reference is not nullable"
        (is (= :string (entry-schema v :library/name))))))
  (testing "through a nullable reference"
    (let [v (view [:shelf/id :author/name])]
      (testing "is :maybe, nil when nothing is referred to"
        (is (= [:maybe :string] (entry-schema v :author/name)))
        (is (m/validate v {:shelf/id 1 :author/name nil}))))))

(deftest view-nested-to-one-test
  (testing "a nested non-nullable reference"
    (let [v (view [:book/id {:book/author [:author/name]}])]
      (testing "is a :one item with the nested items"
        (is (= {:key :book/author :kind :one :nullable? false
                :items [{:key :author/name :kind :own}]}
               (second (sut/items-of v)))))
      (testing "is a nested view rooted at the referred entity"
        (is (= :author (sut/root-of (m/schema (some (fn [[k _ s]] (when (= k :book/author) s)) (m/children v)))))))
      (testing "refuses nil"
        (is (not (m/validate v {:book/id 1 :book/author nil}))))))
  (testing "a nested nullable reference is :maybe"
    (let [v (view [:book/id {:book/editor [:author/name]}])]
      (is (true? (:nullable? (second (sut/items-of v)))))
      (is (m/validate v {:book/id 1 :book/editor nil}))
      (is (m/validate v {:book/id 1 :book/editor {:author/name "Max"}}))))
  (testing "nests to-one references inside each other"
    (let [v (view [:book/id {:book/shelf [:shelf/label {:shelf/library [:library/name]}]}])]
      (is (m/validate v {:book/id 1 :book/shelf {:shelf/label "A" :shelf/library {:library/name "L"}}}))
      (is (= [{:key :shelf/label :kind :own}
              {:key :shelf/library :kind :one :nullable? false :items [{:key :library/name :kind :own}]}]
             (:items (second (sut/items-of v))))))))

(deftest view-relation-test
  (testing "a nested relation"
    (let [v (view [:shelf/id {:shelf/books [:book/title]}])
          item (second (sut/items-of v))]
      (testing "is a :many item joining on the child's reference back, with no params"
        (is (= {:key :shelf/books :kind :many :join :book/shelf :params {}
                :items [{:key :book/title :kind :own}]}
               item)))
      (testing "is a vector of nested views"
        (is (= :vector (m/type (m/schema (some (fn [[k _ s]] (when (= k :shelf/books) s)) (m/children v))))))
        (is (m/validate v {:shelf/id 1 :shelf/books []}))
        (is (m/validate v {:shelf/id 1 :shelf/books [{:book/title "A"}]}))
        (is (not (m/validate v {:shelf/id 1 :shelf/books [{}]}))))))
  (testing "with EQL parameters keeps them on the item"
    (let [params {:where [:= :book/genre "novel"] :order-by [:book/title] :limit 3}
          v (view [:shelf/id {(list :shelf/books params) [:book/title]}])]
      (is (= params (:params (second (sut/items-of v))))))))

(deftest view-splice-test
  (let [base (view [:book/id :book/title])]
    (testing "another view of the same root contributes its keys, items and optionality"
      (let [v (view [base [:book/genre {:optional true}]])]
        (is (= :book (sut/root-of v)))
        (is (= [:book/id :book/title :book/genre] (mapv first (m/children v))))
        (is (= (concat (sut/items-of base) [{:key :book/genre :kind :own}]) (sut/items-of v)))
        (is (true? (entry-optional? v :book/genre)))))
    (testing "keeps a spliced optional key optional"
      (is (true? (entry-optional? (view [(view [[:book/title {:optional true}]]) :book/id]) :book/title))))
    (testing "a spliced nested item keeps its nested schema"
      (let [v (view [(view [:book/id {:book/editor [:author/name]}])])]
        (is (= [:maybe :map] (let [f (entry-schema v :book/editor)] [(first f) (first (second f))])))))))

(deftest view-refusals-test
  (testing "refuses"
    (testing "an attribute the vocabulary lacks"
      (is (= {:entity :book :key :book/nope} (ex-data (thrown #(view [:book/id :book/nope]))))))
    (testing "an attribute no reference of the root reaches"
      (is (= {:entity :library :key :book/title} (ex-data (thrown #(view [:library/id :book/title]))))))
    (testing "a relation selected flat"
      (is (= {:key :shelf/books} (ex-data (thrown #(view [:shelf/id :shelf/books]))))))
    (testing "a value attribute nested"
      (is (= {:key :book/title} (ex-data (thrown #(view [:book/id {:book/title [:author/name]}]))))))
    (testing "a nested key of another entity"
      (is (= {:entity :book :key :shelf/books} (ex-data (thrown #(view [:book/id {:shelf/books [:book/title]}]))))))
    (testing "parameters on a nested to-one reference, which only a relation takes"
      (let [e (thrown #(view [:book/id {(list :book/shelf {:where [:= :shelf/label "A"]}) [:shelf/label]}]))]
        (is (= {:key :book/shelf :params {:where [:= :shelf/label "A"]}} (ex-data e)))
        (is (str/includes? (ex-message e) ":book/shelf is a reference; parameters are a relation's"))))
    (testing "a parameter that is not :where, :order-by or :limit"
      (is (= :shelf/books
             (:key (ex-data (thrown #(view [:shelf/id {'(:shelf/books {:offset 2}) [:book/title]}])))))))
    (testing "an ambiguous path, when two references reach the same entity"
      (is (= #{:book/author :book/editor}
             (set (:through (ex-data (thrown #(view [:book/id :author/name]))))))))
    (testing "splicing a view of a different root"
      (is (= {:entity :book :spliced :author}
             (ex-data (thrown #(view [:book/id (view [:author/name])]))))))
    (testing "a root the vocabulary lacks"
      (is (= {:entity :magazine} (ex-data (thrown #(sut/view vocab [:book/id] :magazine))))))
    (testing "an element that is no selection"
      (is (some? (thrown #(view [:book/id "title"])))))))

(deftest view-relation-bounds-test
  (let [club-view (fn [k] (sut/view clubs [:club/id {k [:member/id]}]))
        rel-schema (fn [v k] (entry-schema v k))]
    (testing "a nested relation's vector is bounded by its cardinality"
      (testing ":* is a plain vector"
        (let [f (rel-schema (club-view :club/any) :club/any)]
          (is (= 2 (count f)))
          (is (= :vector (first f)))
          (is (= :map (first (second f))))))
      (testing ":+ has :min 1 and no :max"
        (is (= {:min 1} (second (rel-schema (club-view :club/some) :club/some)))))
      (testing ":? has :max 1 and no :min"
        (is (= {:max 1} (second (rel-schema (club-view :club/maybe) :club/maybe)))))
      (testing ":repeat keeps both"
        (is (= {:min 2 :max 5} (second (rel-schema (club-view :club/range) :club/range))))))
    (testing "validation honours the bounds"
      (let [v (club-view :club/some)]
        (is (not (m/validate v {:club/id 1 :club/some []})))
        (is (m/validate v {:club/id 1 :club/some [{:member/id 1}]})))
      (let [v (club-view :club/maybe)]
        (is (m/validate v {:club/id 1 :club/maybe []}))
        (is (not (m/validate v {:club/id 1 :club/maybe [{:member/id 1} {:member/id 2}]}))))
      (let [v (club-view :club/range)]
        (is (not (m/validate v {:club/id 1 :club/range [{:member/id 1}]})))
        (is (m/validate v {:club/id 1 :club/range (mapv #(hash-map :member/id %) (range 5))}))
        (is (not (m/validate v {:club/id 1 :club/range (mapv #(hash-map :member/id %) (range 6))})))))
    (testing "a relation narrowed by :where or :limit has no bounds"
      (doseq [params [{:where [:= :member/id 1]} {:limit 1} {:where [:= :member/id 1] :limit 1}]]
        (let [v (sut/view clubs [:club/id {(list :club/some params) [:member/id]}])]
          (is (not (map? (second (entry-schema v :club/some)))) (pr-str params))
          (is (m/validate v {:club/id 1 :club/some []}) (pr-str params)))))
    (testing ":order-by alone keeps the bounds"
      (let [v (sut/view clubs [:club/id {'(:club/some {:order-by [:member/id]}) [:member/id]}])]
        (is (= {:min 1} (second (entry-schema v :club/some))))
        (is (not (m/validate v {:club/id 1 :club/some []})))))))

(deftest wide-view-order-test
  (testing "a view of more than 8 keys keeps selection order"
    (let [selection [:book/title :book/id :shelf/label :book/published-at {:book/author [:author/name]}
                     :book/genre :book/long? :book/editor :book/shelf [:book/author {:optional true}]]
          ;; the last element replaces {:book/author ..} in its place
          expected [:book/title :book/id :shelf/label :book/published-at :book/author
                    :book/genre :book/long? :book/editor :book/shelf]
          v (view selection)]
      (is (< 8 (count expected)))
      (is (= expected (mapv :key (sut/items-of v))))
      (is (= expected (mapv first (m/children v))))
      (is (true? (entry-optional? v :book/author))))))

(deftest carried-condition-test
  (testing "a view carries a condition as written, and does not check it"
    (testing "a relation's :where"
      (let [nonsense [:no-such-operator :no/attribute {:anything "at all"}]
            v (view [{(list :shelf/books {:where nonsense}) [:book/title]}])]
        (is (= nonsense (get-in (sut/items-of v) [0 :params :where])))))
    (testing "a decision's condition"
      (let [nonsense [:= :no/attribute 1]
            v (view [:book/id (list ::odd? {:holds nonsense})])]
        (is (= {:key ::odd? :kind :holds :criteria nonsense} (last (sut/items-of v))))
        (is (m/validate v {:book/id 1 ::odd? true}))))))
