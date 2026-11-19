(ns lexicon.registry-test
  "The vocabulary's attributes as a Malli registry: a schema names an
   attribute where one value passes, as it names a view where a shape does.
   What a function signature written in the domain's words needs."
  (:require
   [lexicon.core :as sut]
   [lexicon.toy :refer [view vocab]]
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
