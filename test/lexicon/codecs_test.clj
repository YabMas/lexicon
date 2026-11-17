(ns lexicon.codecs-test
  "`lexicon.codecs` pinned against its docstrings over the toy vocabulary:
   plain values to view values and change values back. Pure: no database."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [lexicon.changes :as changes]
   [lexicon.codecs :as sut]
   [lexicon.core :as lexicon]
   [lexicon.toy :refer [thrown view vocab]]))

(def ^:private Card
  (view [:book/id :book/genre :book/published-at {:book/editor [:author/name]}
         {:book/shelf [:shelf/label {:shelf/books [:book/genre]}]}]))

(deftest decoder-test
  (let [decode (sut/decoder Card)
        at (java.time.Instant/parse "2026-10-28T10:00:00Z")]
    (testing "turns text into a keyword enum, at every depth"
      (is (= {:book/id 1 :book/genre :novel :book/published-at at :book/editor nil
              :book/shelf {:shelf/label "A" :shelf/books [{:book/genre :poetry}]}}
             (decode {:book/id 1 :book/genre "novel" :book/published-at at :book/editor nil
                      :book/shelf {:shelf/label "A" :shelf/books [{:book/genre "poetry"}]}}))))
    (testing "passes a value it has no rule for unchanged, so a timestamp as text does not check"
      (is (some? (thrown #(decode {:book/id 1 :book/genre "novel" :book/published-at "2026-10-28T12:00:00+02:00"
                                   :book/editor nil :book/shelf {:shelf/label "A" :shelf/books []}})))))
    (testing "passes nil through a :maybe and decodes inside one"
      (is (= {:author/name "Max"}
             (:book/editor (decode {:book/id 1 :book/genre :novel :book/published-at at
                                    :book/editor {:author/name "Max"}
                                    :book/shelf {:shelf/label "A" :shelf/books []}}))))))

  (testing "a codec overrides the type's rule for its attribute"
    (let [legacy {"N" :novel "P" :poetry}
          decode (sut/decoder (view [:book/id :book/genre]) {:book/genre #(get legacy % %)})]
      (is (= {:book/id 1 :book/genre :poetry} (decode {:book/id 1 :book/genre "P"})))))

  (testing "a codec reaches a nested attribute, and never sees nil under :maybe"
    (let [seen (atom [])
          decode (sut/decoder (view [:book/id {:book/editor [:author/name]}])
                              {:author/name (fn [x] (swap! seen conj x) (str/upper-case x))})]
      (is (= {:book/id 1 :book/editor {:author/name "MAX"}}
             (decode {:book/id 1 :book/editor {:author/name "max"}})))
      (is (= {:book/id 2 :book/editor nil} (decode {:book/id 2 :book/editor nil})))
      (is (= ["max"] @seen))))

  (testing "a value that does not check"
    (let [decode (sut/decoder (view [:book/id :book/title :book/genre]))
          e (thrown #(decode {:book/id 1 :book/title "SECRET-TITLE-42" :book/genre "essay"}))]
      (testing "throws ex-info naming the root and the humanized explanation"
        (is (some? e))
        (is (= :book (:entity (ex-data e))))
        (is (contains? (:explain (ex-data e)) :book/genre)))
      (testing "never puts the value in the message"
        (is (not (str/includes? (ex-message e) "SECRET-TITLE-42")))
        (is (not (str/includes? (ex-message e) "essay"))))))

  (testing "a missing required key throws"
    (is (some? (thrown #((sut/decoder (view [:book/id :book/title])) {:book/id 1}))))))

(deftest encoder-test
  (let [c (changes/change vocab [:book/title :book/genre :book/published-at])
        at (java.time.Instant/parse "2026-10-28T10:00:00Z")]
    (testing "checks, then encodes a keyword enum as text, keyed by attribute"
      (is (= {:book/title "A" :book/genre "poetry" :book/published-at at}
             ((sut/encoder c) {:book/title "A" :book/genre :poetry :book/published-at at}))))
    (testing "passes an absent key absent"
      (is (= {:book/title "A"} ((sut/encoder c) {:book/title "A"}))))
    (testing "a codec overrides the type's rule"
      (is (= {:book/genre "P"} ((sut/encoder c {:book/genre #(get {:novel "N" :poetry "P"} % %)}) {:book/genre :poetry}))))
    (testing "a value that is not one of the change"
      (let [e (thrown #((sut/encoder c) {:book/title "SECRET-TITLE-42" :book/genre :essay}))]
        (testing "throws ex-info with the change's entity and the explanation"
          (is (= :book (:entity (ex-data e))))
          (is (contains? (:explain (ex-data e)) :book/genre)))
        (testing "never puts the value in the message"
          (is (not (str/includes? (ex-message e) "SECRET-TITLE-42")))
          (is (not (str/includes? (ex-message e) "essay"))))))
    (testing "refuses a key outside the change"
      (is (some? (thrown #((sut/encoder c) {:book/id 1})))))))

(deftest receiver-test
  (let [v (view [:book/id :book/title :book/genre])]
    (testing "renames row keys through :keys"
      (is (= {:book/id 1 :book/title "A" :book/genre :novel}
             ((sut/receiver v {:keys {:id :book/id :title :book/title :genre :book/genre}})
              {:id 1 :title "A" :genre "novel"}))))
    (testing "passes a key that already is an attribute"
      (is (= {:book/id 1 :book/title "A" :book/genre :novel}
             ((sut/receiver v {:keys {:id :book/id}}) {:id 1 :book/title "A" :book/genre "novel"}))))
    (testing "drops keys the view does not select"
      (is (= {:book/id 1 :book/title "A" :book/genre :novel}
             ((sut/receiver v) {:book/id 1 :book/title "A" :book/genre "novel"
                                :book/shelf 9 :extra "wide"}))))
    (testing "applies a codec"
      (is (= :poetry (:book/genre ((sut/receiver v {:codec {:book/genre #(get {"P" :poetry} % %)}})
                                   {:book/id 1 :book/title "A" :book/genre "P"})))))
    (testing "throws on a missing required key"
      (is (some? (thrown #((sut/receiver v) {:book/id 1 :book/genre "novel"})))))
    (testing "throws on a value that does not decode"
      (is (some? (thrown #((sut/receiver v) {:book/id 1 :book/title "A" :book/genre "essay"})))))))

;; -----------------------------------------------------------------------------
;; Value types the book vocabulary does not carry
;; -----------------------------------------------------------------------------

(def ^:private editions
  "An edition, alone: the value types the codecs have rules for."
  (lexicon/vocabulary
   [[:map
     [:edition/id :int]
     [:edition/code :keyword]
     [:edition/binding [:enum :print/hardback :print/paperback]]
     [:edition/printed-at inst?]
     [:edition/isbn :uuid]
     [:edition/note [:maybe :string]]]]))

(deftest namespaced-keyword-round-trip-test
  (let [c (changes/change editions [:edition/code :edition/binding])
        v (lexicon/view editions [:edition/id :edition/code :edition/binding])
        value {:edition/code :shop/first-run :edition/binding :print/hardback}
        stored ((sut/encoder c) value)]
    (testing "encoding a namespaced keyword keeps its namespace"
      (is (= {:edition/code "shop/first-run" :edition/binding "print/hardback"} stored)))
    (testing "an unqualified keyword encodes to its name"
      (is (= {:edition/code "plain"} ((sut/encoder c) {:edition/code :plain}))))
    (testing "encode, then decode, round-trips"
      (is (= (assoc value :edition/id 1) ((sut/decoder v) (assoc stored :edition/id 1)))))))

(deftest codec-never-sees-nil-test
  (let [calls (atom [])
        codec {:edition/note (fn [x] (swap! calls conj x) (str/upper-case x))}]
    (testing "a decode codec on a [:maybe X] attribute"
      (let [decode (sut/decoder (lexicon/view editions [:edition/id :edition/note]) codec)]
        (testing "passes nil through untouched, without calling the codec"
          (is (= {:edition/id 1 :edition/note nil} (decode {:edition/id 1 :edition/note nil})))
          (is (= [] @calls)))
        (testing "still decodes a value"
          (is (= {:edition/id 2 :edition/note "HI"} (decode {:edition/id 2 :edition/note "hi"})))
          (is (= ["hi"] @calls)))))
    (reset! calls [])
    (testing "an encode codec on a [:maybe X] attribute"
      (let [encode (sut/encoder (changes/change editions [:edition/note]) codec)]
        (is (= {:edition/note nil} (encode {:edition/note nil})))
        (is (= [] @calls))
        (is (= {:edition/note "HI"} (encode {:edition/note "hi"})))))))

(deftest empty-text-is-no-keyword-test
  (testing "\"\" does not decode to a keyword, so it fails validation"
    (let [e (thrown #((sut/decoder (lexicon/view editions [:edition/id :edition/code]))
                      {:edition/id 1 :edition/code ""}))]
      (is (some? e))
      (is (contains? (:explain (ex-data e)) :edition/code))))
  (testing "\"\" does not decode to a keyword enum member either"
    (is (some? (thrown #((sut/decoder (lexicon/view editions [:edition/binding])) {:edition/binding ""}))))))

