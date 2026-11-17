(ns lexicon.changes-test
  "`lexicon.changes` pinned against its docstrings over the toy vocabulary.
   Pure: no database."
  (:require
   [clojure.test :refer [deftest is testing]]
   [lexicon.changes :as sut]
   [lexicon.toy :refer [thrown view vocab]]
   [malli.core :as m]))

(defn- entry-optional?
  [s k]
  (->> (m/children s)
       (filter #(= k (first %)))
       first
       second
       :optional
       boolean))

(deftest change-test
  (let [c (sut/change vocab [:book/title :book/genre :book/shelf])]
    (testing "names the entity it changes"
      (is (= :book (sut/change-of c)))
      (is (nil? (sut/change-of (view [:book/id]))))
      (is (nil? (sut/change-of :not-a-schema))))
    (testing "makes every key optional"
      (is (m/validate c {}))
      (is (m/validate c {:book/title "A"}))
      (is (every? #(true? (entry-optional? c %)) [:book/title :book/genre :book/shelf])))
    (testing "keeps each attribute's schema"
      (is (not (m/validate c {:book/genre :essay}))))
    (testing "is closed"
      (is (not (m/validate c {:book/title "A" :book/id 1})))
      (is (not (m/validate c {:book/title "A" :author/name "B"})))))
  (testing "refuses"
    (testing "a derived attribute"
      (is (= {:entity :book :key :book/long?} (ex-data (thrown #(sut/change vocab [:book/title :book/long?]))))))
    (testing "a relation"
      (is (= {:entity :shelf :key :shelf/books} (ex-data (thrown #(sut/change vocab [:shelf/books]))))))
    (testing "another entity's attribute"
      (is (= {:entity :book :key :shelf/label} (ex-data (thrown #(sut/change vocab [:book/title :shelf/label]))))))
    (testing "an attribute the vocabulary lacks"
      (is (= {:entity :book :key :book/nope} (ex-data (thrown #(sut/change vocab [:book/nope]))))))))

(deftest change-refusals-test
  (testing "change refuses"
    (testing "an empty key list"
      (is (some? (thrown #(sut/change vocab [])))))
    (testing "the entity's id key"
      (is (= {:entity :book :key :book/id} (ex-data (thrown #(sut/change vocab [:book/id])))))
      (is (= {:entity :book :key :book/id} (ex-data (thrown #(sut/change vocab [:book/title :book/id]))))))))
