(ns lexicon.registry-test
  "The vocabulary's attributes as a Malli registry: a schema names an
   attribute where one value passes, as it names a view where a shape does.
   What a function signature written in the domain's words needs."
  (:require
   [lexicon.core :as sut]
   [lexicon.toy :refer [thrown view vocab]]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

(def ^:private options
  {:registry (merge (m/default-schemas) (sut/registry vocab))})

(def ^:private ShelfLabel (view [:shelf/id :shelf/label]))

(deftest registry-test
  (testing "every attribute of every entity, under its own key"
    (let [r (sut/registry vocab)]
      (is (= (set (mapcat :order (vals (sut/entities vocab)))) (set (keys r))))
      (is (= :int (m/form (r :shelf/id))))
      (is (= [:maybe :int] (m/form (r :shelf/curator))))))
  (testing "an attribute named in a schema is the schema it was declared with"
    (is (m/validate :shelf/id 7 options))
    (is (not (m/validate :shelf/id "seven" options)))
    (is (m/validate [:vector :book/genre] [:novel :poetry] options))
    (is (not (m/validate [:vector :book/genre] [:essay] options))))
  (testing "a signature in the domain's words: an attribute in, a view out"
    (let [sig (m/schema [:=> [:cat :shelf/id] ShelfLabel] options)
          [in out] (m/children sig)]
      (is (= [:cat :shelf/id] (m/form in)) "the form keeps the word, not what it stands for")
      (is (m/validate in [7]))
      (is (not (m/validate in ["seven"])))
      (is (m/validate out {:shelf/id 7 :shelf/label "poetry"}))
      (is (not (m/validate out {:shelf/id 7})))))
  (testing "a word the vocabulary lacks is refused by Malli, as any unknown schema is"
    (is (thrown? Exception (m/schema :shelf/colour options)))))

(deftest views-test
  (let [desk (sut/views vocab {:desk/shelf-label [:shelf/id :shelf/label]
                               :desk/summary [:book/id :book/title]
                               :catalogue/summary (view [:book/id :book/genre])})
        options {:registry (merge (m/default-schemas) (sut/registry vocab desk))}]
    (testing "each name to its view"
      (is (= #{:desk/shelf-label :desk/summary :catalogue/summary} (set (keys desk))))
      (is (every? sut/view? (vals desk)))
      (is (= :shelf (sut/root-of (desk :desk/shelf-label)))))
    (testing "a name is whole: two uses may each have a summary"
      (is (m/validate :desk/summary {:book/id 1 :book/title "t"} options))
      (is (not (m/validate :catalogue/summary {:book/id 1 :book/title "t"} options))))
    (testing "a signature is all words: an attribute in, a named view out"
      (let [sig (m/schema [:=> [:cat :shelf/id] :desk/shelf-label] options)
            [in out] (m/children sig)]
        (is (= [:=> [:cat :shelf/id] :desk/shelf-label] (m/form sig)))
        (is (m/validate in [7]))
        (is (m/validate out {:shelf/id 7 :shelf/label "poetry"}))
        (is (not (m/validate out {:shelf/id 7})))))
    (testing "a view is named for its use, never in a shape's namespace"
      (is (re-find #"holds its attributes"
                   (ex-message (thrown #(sut/views vocab {:shelf/label-only [:shelf/label]})))))
      (is (re-find #"qualified keyword"
                   (ex-message (thrown #(sut/views vocab {:summary [:book/id]}))))))
    (testing "a name given in two maps is refused"
      (is (re-find #"named twice"
                   (ex-message (thrown #(sut/registry vocab desk {:desk/summary (view [:book/id])}))))))))
