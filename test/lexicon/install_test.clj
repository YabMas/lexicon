(ns lexicon.install-test
  "Installing a vocabulary's words: a schema written in them resolves with
   no registry passed, which is what a function's signature needs."
  (:require
   [lexicon.core :as lexicon]
   [lexicon.install :as sut]
   [lexicon.toy :refer [thrown vocab]]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

(deftest install-test
  (is (identical? vocab (sut/vocabulary! vocab)))
  (let [desk (sut/views! (lexicon/views vocab {:desk/shelf-label [:shelf/id :shelf/label]}))]
    (testing "an attribute and a view resolve with no registry passed"
      (is (m/validate :shelf/id 7))
      (is (not (m/validate :shelf/id "seven")))
      (is (m/validate [:=> [:cat :shelf/id] :desk/shelf-label] (fn [_] nil))
          "the signature is a schema")
      (is (m/validate :desk/shelf-label {:shelf/id 7 :shelf/label "poetry"}))
      (is (not (m/validate :desk/shelf-label {:shelf/id 7}))))
    (testing "Malli's own schemas are still there"
      (is (m/validate [:vector :int] [1 2])))
    (testing "the installed view, by name"
      (is (identical? (desk :desk/shelf-label) (sut/view :desk/shelf-label)))
      (is (re-find #"no view" (ex-message (thrown #(sut/view :desk/missing)))))
      (is (re-find #"no view" (ex-message (thrown #(sut/view :shelf/id))))))
    (testing "installing the vocabulary again keeps the views"
      (sut/vocabulary! vocab)
      (is (m/validate :desk/shelf-label {:shelf/id 7 :shelf/label "poetry"})))
    (testing "only a named view is installed as one"
      (is (re-find #"not a named view" (ex-message (thrown #(sut/views! {:desk/n :int}))))))))
