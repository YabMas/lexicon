(ns lexicon.conditions-test
  "`lexicon.conditions` pinned against its docstrings over
   the toy vocabulary. Pure: no database."
  (:require
   [lexicon.core :as lexicon]
   [lexicon.conditions :as sut]
   [lexicon.toy :refer [Author Book Shelf thrown vocab]]
   [clojure.test :refer [deftest is testing]]))

(def ^:private ShelvedLibrary
  [:map
   [:library/id :int]
   [:library/name :string]
   [:library/shelves {:lexicon/many :shelf/library :optional true} [:* :int]]])

(def ^:private shelved-vocab (lexicon/vocabulary [ShelvedLibrary Author Shelf Book]))

(deftest normalize-test
  (testing "keeps an own attribute's comparison"
    (is (= [:= :book/genre :novel] (sut/normalize vocab :book [:= :book/genre :novel]))))
  (testing "reaches another entity's attribute through the one reference to it"
    (is (= [:some :book/shelf [:= :shelf/label "A"]] (sut/normalize vocab :book [:= :shelf/label "A"]))))
  (testing "rewrites a foreign attribute inside :some against the entity it reaches"
    (is (= [:some :book/shelf [:some :shelf/library [:= :library/name "City"]]]
           (sut/normalize vocab :book [:some :book/shelf [:= :library/name "City"]])))
    (is (some? (thrown #(sut/normalize vocab :book [:= :library/name "City"])))
        "an attribute two references away is reached as a view path is: one reference"))
  (testing "folds constants"
    (is (true? (sut/normalize vocab :book [:or false true [:= :book/genre :novel]])))
    (is (false? (sut/normalize vocab :book [:and [:= :book/genre :novel] false])))
    (is (= [:= :book/genre :novel] (sut/normalize vocab :book [:and true [:= :book/genre :novel]])))
    (is (false? (sut/normalize vocab :book [:in :book/id #{}])))
    (is (false? (sut/normalize vocab :book [:some :book/shelf [:and false]])))
    (is (true? (sut/normalize vocab :book [:not false]))))
  (testing "reads nil in an :in as a comparison with nil"
    (is (= [:= :shelf/curator nil] (sut/normalize vocab :shelf [:in :shelf/curator #{nil}])))
    (is (= [:or [:= :shelf/curator nil] [:in :shelf/curator #{7}]]
           (sut/normalize vocab :shelf [:in :shelf/curator [7 nil]]))))
  (testing "the members of a junction are in one order, however they were written"
    (is (= (sut/normalize vocab :book [:or [:= :book/genre :novel] [:in :book/id #{1}]])
           (sut/normalize vocab :book [:or [:in :book/id #{1}] [:= :book/genre :novel]]))))
  (testing "a reference that is never nil reaches an instance, so crossing it to any at all is true"
    (is (true? (sut/normalize vocab :book [:some :book/shelf true])))
    (is (= [:some :shelf/curator true] (sut/normalize vocab :shelf [:some :shelf/curator true]))))
  (testing "keeps a parameter in place of a value"
    (is (= [:= :book/author [:param :reader]] (sut/normalize vocab :book [:= :book/author [:param :reader]]))))
  (testing "keeps a parameter as an :in's values, to be bound whole"
    (is (= [:in :book/id [:param :ids]] (sut/normalize vocab :book [:in :book/id [:param :ids]])))
    (is (= [:some :book/shelf [:in :shelf/id [:param :ids]]]
           (sut/normalize vocab :book [:in :shelf/id [:param :ids]]))))
  (testing "keeps an ordering, and folds one against nil to false"
    (is (= [:< :book/published-at #inst "2020-01-01"]
           (sut/normalize vocab :book [:< :book/published-at #inst "2020-01-01"])))
    (is (= [:some :book/shelf [:>= :shelf/id [:param :from]]] (sut/normalize vocab :book [:>= :shelf/id [:param :from]])))
    (is (false? (sut/normalize vocab :shelf [:< :shelf/curator nil])))
    (is (some? (thrown #(sut/normalize vocab :book [:< :book/id "x"])))))
  (testing "a nil literal is never refused: it is the absence of a value, compared as one"
    (is (= [:= :book/id nil] (sut/normalize vocab :book [:= :book/id nil]))))
  (testing "nested junctions of one kind flatten, so a rule's arms are all at the top"
    (is (= [:or [:= :book/id 1] [:= :book/id 2] [:= :book/id 3]]
           (sut/normalize vocab :book [:or [:= :book/id 1] [:or [:= :book/id 2] [:= :book/id 3]]])))
    (is (= 3 (count (sut/arms (sut/normalize vocab :book [:or [:= :book/id 1] [:or [:= :book/id 2] [:= :book/id 3]]]))))))
  (testing "refuses a parameter tested: it is folded first"
    (is (some? (thrown #(sut/normalize vocab :book [:= [:param :role] "admin"])))))
  (testing "throws for what the vocabulary does not reach or allow"
    (is (some? (thrown #(sut/normalize vocab :book [:= :book/nope 1]))))
    (is (some? (thrown #(sut/normalize vocab :book [:= :author/name "x"])))
        "two references reach :author: the one meant is crossed with :some")
    (is (some? (thrown #(sut/normalize vocab :book [:= :book/genre :drama])))
        "a literal the attribute's schema refuses")
    (is (some? (thrown #(sut/normalize vocab :book [:some :book/title [:= :author/id 1]]))))
    (is (some? (thrown #(sut/normalize vocab :shelf [:= :shelf/books 1])))
        "a relation is crossed, never compared")))

(deftest fold-test
  (let [c [:or [:= [:param :role] "admin"]
           [:and [:in [:param :role] #{"staff" "admin"}] [:in :book/id [:param :ids]]]
           [:= :book/author [:param :reader]]]]
    (testing "a parameter tested becomes a constant, its collection an :in's values, and the rest stays"
      (is (= [:or false [:and true [:in :book/id #{1 2}]] [:= :book/author [:param :reader]]]
             (sut/fold c {:role "staff" :ids [1 2]})))
      (is (= [:or [:= :book/author [:param :reader]] [:in :book/id #{1 2}]]
             (sut/normalize vocab :book (sut/fold c {:role "staff" :ids [1 2]})))))
    (testing "a parameter bound to nil tests false and equals nothing"
      (is (false? (sut/normalize vocab :book (sut/fold c {:role nil :ids [] :reader nil})))))
    (testing "a parameter's collection is folded without nil, as it is bound"
      (is (= [:in :book/editor #{3}] (sut/fold [:in :book/editor [:param :eds]] {:eds [nil 3]})))
      (is (false? (sut/normalize vocab :book (sut/fold [:in :book/editor [:param :eds]] {:eds #{nil}})))))
    (testing "a test of a given parameter against one not given is left for later"
      (is (= [:not [:= [:param :role] [:param :other]]]
             (sut/fold [:not [:= [:param :role] [:param :other]]] {:role "x"})))
      (is (= [:in [:param :role] [:param :others]] (sut/fold [:in [:param :role] [:param :others]] {:role "x"}))))
    (testing "leaves a parameter it is not given"
      (is (= [:= :book/author [:param :reader]] (sut/fold [:= :book/author [:param :reader]] {:role "x"}))))))

(deftest lift-and-arms-test
  (is (= [:some :book/shelf [:some :shelf/library [:= :library/id 1]]]
         (sut/lift [:book/shelf :shelf/library] [:= :library/id 1])))
  (is (true? (sut/lift [:book/shelf] true)))
  (is (= [[:= :book/id 1] [:= :book/id 2]] (sut/arms [:or [:= :book/id 1] [:= :book/id 2]])))
  (is (= [[:= :book/id 1]] (sut/arms [:= :book/id 1]))))

(deftest reads-and-holds-test
  (let [c (sut/normalize shelved-vocab :library
                         [:or [:= :library/id [:param :home]]
                          [:some :library/shelves [:= :shelf/label "A"]]
                          [:not [:= :library/name "Closed"]]])]
    (testing "reads selects each compared attribute and each crossing, nested, with every id"
      (is (= [:library/id :library/name {:library/shelves [:shelf/id :shelf/label]}]
             (sut/reads shelved-vocab :library c))))
    (testing "holds? decides on a value holding what reads selects, the parameters bound"
      (let [value {:library/id 1 :library/name "Closed" :library/shelves [{:shelf/id 3 :shelf/label "B"}]}]
        (is (true? (sut/holds? shelved-vocab :library c value {:home 1})))
        (is (false? (sut/holds? shelved-vocab :library c value {:home 2})))
        (is (true? (sut/holds? shelved-vocab :library c (assoc-in value [:library/shelves 0 :shelf/label] "A") {:home 2})))
        (is (true? (sut/holds? shelved-vocab :library c (assoc value :library/name "Open") {:home 2})))))
    (testing "a reference compared and crossed in one condition is read nested, and compared by its id"
      (let [c (sut/normalize vocab :shelf [:and [:= :shelf/library 1] [:= :library/name "City"]])
            value {:shelf/id 3 :shelf/library {:library/id 1 :library/name "City"}}]
        (is (= [:shelf/id {:shelf/library [:library/id :library/name]}] (sut/reads vocab :shelf c)))
        (is (true? (sut/holds? vocab :shelf c value {})))
        (is (false? (sut/holds? vocab :shelf c (assoc-in value [:shelf/library :library/id] 2) {})))))
    (testing "throws for a parameter left unbound"
      (is (some? (thrown #(sut/holds? shelved-vocab :library c {:library/id 1} {}))))))
  (testing "a literal nil is a value; a parameter bound to nil equals nothing"
    (let [by (fn [c] (sut/normalize vocab :shelf c))
          none {:shelf/curator nil}]
      (is (true? (sut/holds? vocab :shelf (by [:= :shelf/curator nil]) none {}))
          "a literal nil holds where the attribute is nil")
      (is (true? (sut/holds? vocab :shelf (by [:in :shelf/curator #{7 nil}]) none {})))
      (is (false? (sut/holds? vocab :shelf (by [:< :shelf/curator 9]) none {}))
          "nothing is before or after nil")
      (is (true? (sut/holds? vocab :shelf (by [:not [:< :shelf/curator 9]]) none {}))
          "so the :not of an ordering holds where the attribute is nil")
      (is (true? (sut/holds? vocab :shelf (by [:<= :shelf/curator [:param :top]]) {:shelf/curator 7} {:top 7})))
      (is (false? (sut/holds? vocab :shelf (by [:> :shelf/curator [:param :top]]) {:shelf/curator 7} {:top nil})))
      (is (false? (sut/holds? vocab :shelf (by [:in :shelf/curator [:param :curators]]) none {:curators [nil 7]}))
          "nil is no member of a bound collection")
      (is (true? (sut/holds? vocab :shelf (by [:in :shelf/curator [:param :curators]]) {:shelf/curator 7} {:curators #{7 8}})))
      (is (false? (sut/holds? vocab :shelf (by [:in :shelf/curator [:param :curators]]) {:shelf/curator 7} {:curators #{}})))
      (is (false? (sut/holds? vocab :shelf (by [:= :shelf/curator [:param :reader]]) none {:reader nil}))
          "a nil parameter matches no nil attribute")
      (is (true? (sut/holds? vocab :shelf (by [:not [:= :shelf/curator [:param :reader]]]) none {:reader nil}))
          "and its negation holds")
      (is (false? (sut/holds? vocab :shelf (by [:= :shelf/curator [:param :reader]]) {:shelf/curator 7} {:reader nil})))
      (is (true? (sut/holds? vocab :shelf (by [:= :shelf/curator [:param :reader]]) {:shelf/curator 7} {:reader 7})))))
  (testing "a crossing of a nil reference holds nothing"
    (let [c (sut/normalize vocab :shelf [:some :shelf/curator [:= :author/name "x"]])]
      (is (false? (sut/holds? vocab :shelf c {:shelf/curator nil} {})))
      (is (true? (sut/holds? vocab :shelf c {:shelf/curator {:author/id 1 :author/name "x"}} {}))))))
