(ns lexicon.uses-test
  "Several vocabularies: each names its own shapes, one refers to another's
   entity by its one name, and no name has two owners."
  (:require
   [lexicon.core :as sut]
   [lexicon.install :as install]
   [lexicon.toy :refer [thrown]]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;; A vocabulary of its own: how a visit to a website is handled. It knows
;; nothing of what the site is about.
(def Session
  [:map
   [:web.session/id :string]
   [:web.session/started inst?]])

(def Request
  [:map
   [:web.request/id :string]
   [:web.request/path :string]
   [:web.request/session {:lexicon/ref :web.session} [:maybe :string]]])

(def web (sut/vocabulary [Session Request] {:name :web}))

;; A second one, which says who a session belongs to.
(def Member
  [:map
   [:member/id :int]
   [:member/name :string]
   [:member/logins {:lexicon/many :login/member :optional true} [:* :int]]])

(def Login
  [:map
   [:login/id :int]
   [:login/member {:lexicon/ref :member :lexicon/parent true} :int]
   [:login/session {:lexicon/ref :web.session} :string]])

(def club (sut/vocabulary [Member Login] {:name :club :uses [web]}))

(deftest uses-test
  (testing "a vocabulary has a name and the vocabularies it uses"
    (is (= :club (sut/name-of club)))
    (is (= [web] (sut/uses club)))
    (is (nil? (sut/name-of (sut/vocabulary [Session])))))
  (testing "its own shapes are its own; what it uses it only sees"
    (is (= #{:member :login} (set (keys (sut/entities club)))))
    (is (= :web.session (:name (sut/entity-named club :web.session))))
    (is (= :reference (:kind (sut/attribute-of club :login/session))))
    (is (some? (sut/attribute-of club :web.session/started)))
    (is (not (contains? (sut/registry club) :web.session/id))))
  (testing "a reference names another vocabulary's entity, and is in the graph"
    (is (some #(= {:entity :login :key :login/session :refers-to :web.session :parent? false} %)
              (:edges (sut/graph club)))))
  (testing "a view reads through it"
    (let [v (sut/view club [:login/id :member/name :web.session/started])]
      (is (= [:login :member :web.session] (:entities (sut/describe-view v))))
      (is (= [:login/member :login/session] (:crossed (sut/describe-view v))))))
  (testing "the used vocabulary knows nothing of the one using it"
    (is (nil? (sut/attribute-of web :member/id)))
    (is (re-find #"not in the vocabulary"
                 (ex-message (thrown #(sut/vocabulary [Login] {:name :loose}))))))
  (testing "a name has one owner"
    (is (re-find #"belongs to vocabulary :web"
                 (ex-message (thrown #(sut/vocabulary [Member Session] {:name :club :uses [web]})))))
    (is (re-find #"holds its attributes"
                 (ex-message (thrown #(sut/views club {:web.session/short [:member/id]})))))))

(deftest installing-several-test
  (install/vocabulary! web)
  (install/vocabulary! club)
  (testing "both vocabularies' words resolve"
    (is (m/validate :web.request/path "/"))
    (is (m/validate :member/name "Ada")))
  (testing "installing again is a reload"
    (is (identical? web (install/vocabulary! web))))
  (testing "a shape another vocabulary installed is refused"
    (is (re-find #"belongs to vocabulary :web"
                 (ex-message (thrown #(install/vocabulary!
                                       (sut/vocabulary [Session] {:name :other})))))))
  (testing "a view is named in no installed shape's namespace"
    (is (re-find #"a shape of vocabulary :web"
                 (ex-message (thrown #(install/views!
                                       (sut/views (sut/vocabulary [[:map [:solo/id :int]]] {:name :solo})
                                                  {:web.session/mine [:solo/id]})))))))
  (testing "a shape cannot take an installed view's namespace"
    (install/views! (sut/views club {:door/entry [:member/id :member/name]}))
    (is (re-find #"namespace of an installed view"
                 (ex-message (thrown #(install/vocabulary!
                                       (sut/vocabulary [[:map [:door/id :int]]] {:name :doors}))))))))
