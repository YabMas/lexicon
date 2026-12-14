(ns lexicon.domain-test
  "What a domain's words may do: lifecycles and multiplicity on the
   vocabulary's entries, a stored reference to many, and the behaviour,
   actors and scenarios declared beside the entities (`domain`), read back
   as plain data (`describe`, `describe-domain`). Over the toy lending desk
   in `lexicon.toy`. Every condition is carried as written and never read."
  (:require
   [clojure.test :refer [deftest is testing]]
   [lexicon.core :as sut]
   [lexicon.toy :as toy :refer [Address Author Book Library Loan Patron Shelf thrown]]))

(defn- attr [vocab e k]
  (some #(when (= k (:key %)) %) (get-in (sut/describe vocab) [:entities e :attributes])))

(defn- vocab-of [& entries]
  (sut/vocabulary [Library Author Shelf Book Patron Address Loan
                   (into [:map [:copy/id :int]] entries)]))

;; -----------------------------------------------------------------------------
;; The vocabulary's new words
;; -----------------------------------------------------------------------------

(deftest a-stored-reference-to-many
  (testing "is a reference whose schema is a Malli collection of ids"
    (is (= {:key :hold/copies :kind :refs :to :copy :optional? false :schema [:set :int]
            :card [1 :n] :inverse [0 1] :while '[[?self :hold/status :waiting]]
            :properties {:doc "the copies it waits for"}}
           (attr toy/lending :hold :hold/copies))))
  (testing "is an edge of the graph, marked as to many"
    (is (some #{{:entity :hold :key :hold/copies :refers-to :copy :parent? false :many? true}}
              (:edges (sut/graph toy/lending)))))
  (testing "is nested in a view as a vector of what it names"
    (let [v (sut/view toy/lending [:hold/id {:hold/copies [:copy/status]}])]
      (is (= [:hold/id :hold/copies :copy/status] (:attributes (sut/describe-view v))))
      (is (= [:hold :copy] (:entities (sut/describe-view v))))))
  (testing "is not reached through, as only one reference is"
    (is (thrown? clojure.lang.ExceptionInfo (sut/view toy/lending [:hold/id :copy/status]))))
  (testing "refuses a parent, which is one"
    (is (= {:key :copy/shelves}
           (ex-data (thrown #(vocab-of [:copy/shelves {:lexicon/ref :shelf :lexicon/parent true} [:set :int]])))))))

(deftest multiplicity
  (testing "a to-one reference may bound its one value"
    (is (= [1 1] (:card (attr (vocab-of [:copy/shelf {:lexicon/ref :shelf :lexicon/card [1 1]} [:maybe :int]])
                              :copy :copy/shelf)))))
  (testing "refuses"
    (testing "a bound that is no [min max]"
      (doseq [b [[1] [2 1] [-1 :n] [0 0] [0 :many] '(0 1)]]
        (is (thrown? clojure.lang.ExceptionInfo
                     (vocab-of [:copy/shelves {:lexicon/ref :shelf :lexicon/card b} [:set :int]]))
            (pr-str b))))
    (testing "more than one on a reference to one"
      (is (= {:key :copy/shelf :lexicon/card [0 :n]}
             (ex-data (thrown #(vocab-of [:copy/shelf {:lexicon/ref :shelf :lexicon/card [0 :n]} :int]))))))
    (testing "a multiplicity on what is no reference"
      (is (= {:key :copy/label}
             (ex-data (thrown #(vocab-of [:copy/label {:lexicon/card [1 1]} :string]))))))
    (testing "a condition with nothing to qualify"
      (is (= {:key :copy/shelf}
             (ex-data (thrown #(vocab-of [:copy/shelf {:lexicon/ref :shelf :lexicon/while '[[?self :copy/id _]]} :int]))))))))

(deftest a-lifecycle
  (testing "is read back on its attribute"
    (is (= {:doc "lent and returned until it is lost"
            :initial #{:shelved}
            :edges {:shelved #{:lent :lost} :lent #{:shelved :lost}}
            :terminal #{:lost}}
           (:lifecycle (attr toy/lending :copy :copy/status)))))
  (let [status (fn [lc] [:copy/status {:lexicon/lifecycle lc} [:enum :shelved :lent :lost]])]
    (testing "names only values of its attribute"
      (is (thrown? clojure.lang.ExceptionInfo (vocab-of (status {:initial #{:new} :edges {}}))))
      (is (thrown? clojure.lang.ExceptionInfo (vocab-of (status {:initial #{:shelved} :edges {:shelved #{:gone}}}))))
      (is (thrown? clojure.lang.ExceptionInfo (vocab-of (status {:initial #{:shelved} :edges {} :terminal #{:gone}})))))
    (testing "has an initial state"
      (is (thrown? clojure.lang.ExceptionInfo (vocab-of (status {:initial #{} :edges {}})))))
    (testing "has no edge out of a terminal state"
      (is (= {:key :copy/status :terminal [:lost]}
             (ex-data (thrown #(vocab-of (status {:initial #{:shelved} :edges {:shelved #{:lost} :lost #{:shelved}}
                                                  :terminal #{:lost}})))))))
    (testing "takes no other key"
      (is (thrown? clojure.lang.ExceptionInfo (vocab-of (status {:initial #{:shelved} :edges {} :final #{:lost}}))))))
  (testing "may be over false and true, which are states like any other"
    (is (= {:initial #{false} :edges {false #{true}} :terminal #{true}}
           (-> (vocab-of [:copy/lost? {:lexicon/lifecycle {:initial #{false} :edges {false #{true}} :terminal #{true}}}
                          [:enum false true]])
               (sut/attribute-of :copy/lost?)
               :lifecycle))))
  (testing "is only on an enumerated attribute"
    (is (thrown? clojure.lang.ExceptionInfo
                 (vocab-of [:copy/label {:lexicon/lifecycle {:initial #{"a"} :edges {}}} :string])))
    (is (thrown? clojure.lang.ExceptionInfo
                 (vocab-of [:copy/shelf {:lexicon/ref :shelf :lexicon/lifecycle {:initial #{1} :edges {}}} :int])))))

(deftest a-derived-attribute-may-be-a-named-query
  (is (= {:key :hold/overdue? :kind :derived :query 'hold/overdue :optional? true :schema :boolean}
         (attr toy/lending :hold :hold/overdue?)))
  (is (thrown? clojure.lang.ExceptionInfo (vocab-of [:copy/x {:lexicon/derived "hold/overdue"} :boolean]))))

;; -----------------------------------------------------------------------------
;; The domain
;; -----------------------------------------------------------------------------

(defn- problems
  "The problems `domain` throws for `decl` (the toy's, with `f` applied)."
  [f]
  (:problems (ex-data (thrown #(sut/domain toy/lending (f toy/lending-domain-decl))))))

(defn- with-item
  "The toy declarations with item `i` of behaviour `b`'s `k` replaced by
   `(f item)`."
  [b k i f]
  (fn [decl] (update-in decl [:behaviour b k i] f)))

(deftest a-domain-reads-back-as-data
  (let [d (sut/describe-domain toy/lending-domain)]
    (testing "a behaviour's doc is read back by its entity"
      (is (= {:copy "A copy is lent, returned and held for patrons."} (:docs d))))
    (testing "every declaration as written, with the entity it is beside"
      (is (= [[:copy 'copy/out] [:hold 'hold/overdue]] (mapv (juxt :entity :name) (:queries d))))
      (is (= '[copy/on-the-shelf copy/held-for-nobody-else copy/lendable] (mapv :name (:requirements d))))
      (is (= [:copy/lend :copy/return :hold/place] (mapv :name (:actions d))))
      (is (= '[(copy/lendable ?c ?p)] (:requires (first (:actions d)))))
      (is (= [:copy/a-lost-copy-is-no-longer-held :copy/an-overdue-copy-is-chased] (mapv :name (:consequences d))))
      (is (= {:name :copy/owes-returning :doc "A patron owes back every copy they borrowed." :actor :patron
              :whenever '[[?c :copy/status :lent]] :owes '[[:copy/return {:copy ?c}]] :entity :copy}
             (first (:obligations d))))
      (is (= [:copy/lent-has-a-borrower] (mapv :name (:invariants d)))))
    (testing "the actors and scenarios, named"
      (is (= [:librarian :patron] (mapv :name (:actors d))))
      (is (= '{:copy/return {:doc "Returns only a copy they borrowed." :holds [[?c :copy/borrower _]]}}
             (:assumes (second (:actors d)))))
      (is (= ["a copy is lent and comes back"] (mapv :name (:scenarios d)))))
    (testing "the views the actors see, described"
      (is (= #{:desk/copy :desk/hold :reader/hold} (set (keys (:views d)))))
      (is (= [:hold :copy] (get-in d [:views :desk/hold :entities]))))
    (testing "the vocabulary, with its lifecycles"
      (is (= #{:waiting} (:initial (:lifecycle (attr toy/lending :hold :hold/status)))))
      (is (= (sut/describe toy/lending) (:vocabulary d))))
    (testing "and the named values, and the clock"
      (is (= {:days [:enum 7 14]} (:values d)))
      (is (= :clock/now (:clock d))))
    (is (= toy/lending (sut/vocabulary-of toy/lending-domain)))))

(deftest a-condition-is-carried-never-read
  (let [nonsense '[[?x :no/such-attribute 1] (no-such-query ?x) [(launch-missiles!)]]
        d (sut/domain toy/lending
                      (-> toy/lending-domain-decl
                          (assoc-in [:behaviour 0 :lexicon/actions 0 :where] nonsense)
                          (assoc-in [:behaviour 0 :lexicon/invariants 0 :violation] nonsense)))]
    (is (= nonsense (:where (first (:actions (sut/describe-domain d))))))))

(deftest every-word-named-exists
  (testing "an attribute an effect writes"
    (is (= [{:problem :unknown-attribute :at [:action :copy/lend] :attribute :copy/nope}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :effects '[[:set ?c :copy/nope 1]]))))))
  (testing "an entity an input names"
    (is (= [{:problem :unknown-entity :at [:action :copy/lend] :input :copy :entity :cop}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc-in % [:input 0 2] [:ref :cop]))))))
  (testing "an attribute an entity is created with"
    (is (= [{:problem :not-an-attribute-of :at [:action :hold/place] :entity :hold :attribute :copy/status}]
           (problems (with-item 1 :lexicon/actions 0
                       #(assoc % :effects '[[:create ?h :hold {:hold/patron ?p :copy/status :lent}]]))))))
  (testing "a state a move names, and the edge it takes"
    (is (= [{:problem :unknown-state :at [:action :copy/lend] :attribute :copy/status :state :borrowed}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :moves '{?c {:copy/status [:shelved :borrowed]}})))))
    (is (= [{:problem :undeclared-edge :at [:action :copy/lend] :attribute :copy/status :from :lost :to :lent}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :moves '{?c {:copy/status [#{:shelved :lost} :lent]}})))))
    (is (= [{:problem :moves-no-lifecycle :at [:action :copy/lend] :attribute :copy/due}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :moves '{?c {:copy/due [1 2]}}))))))
  (testing "a requirement, and how many arguments it takes"
    (is (= [{:problem :unknown-requirement :at [:action :copy/lend] :requirement 'copy/nope}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :requires '[(copy/nope ?c)])))))
    (is (= [{:problem :requirement-arity :at [:action :copy/lend] :requirement 'copy/lendable :takes 2 :given 1}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :requires '[(copy/lendable ?c)])))))
    (is (= [{:problem :unknown-requirement :at [:requirement 'copy/lendable] :requirement 'copy/gone}]
           (problems (with-item 0 :lexicon/requirements 2 #(assoc % :all '[copy/on-the-shelf copy/gone]))))))
  (testing "an actor who takes an action or owes one"
    (is (= [{:problem :unknown-actor :at [:action :copy/lend] :actor :clerk}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :by :clerk)))))
    (is (= [{:problem :unknown-actor :at [:obligation :copy/owes-returning] :actor :clerk}]
           (problems (with-item 0 :lexicon/obligations 0 #(assoc % :actor :clerk))))))
  (testing "an action a trigger, an obligation, a promise or a scenario names, and its input keys"
    (is (= [{:problem :unknown-action :at [:consequence :copy/a-lost-copy-is-no-longer-held] :action :copy/lose}]
           (problems (with-item 0 :lexicon/consequences 0 #(assoc % :when '[:completed :copy/lose {:copy ?c}])))))
    (is (= [{:problem :not-an-input-of :at [:obligation :copy/owes-returning] :action :copy/return :key :book}]
           (problems (with-item 0 :lexicon/obligations 0 #(assoc % :owes '[[:copy/return {:book ?c}]])))))
    (is (= [{:problem :unknown-action :at [:actor :patron] :action :copy/steal}]
           (problems #(assoc-in % [:actors 1 :assumes] '{:copy/steal {:holds []}}))))
    (is (= [{:problem :not-an-input-of :at [:scenario "a copy is lent and comes back" 3] :action :copy/return :key :book}]
           (problems #(assoc-in % [:scenarios 0 :steps 3] [:copy/return {:book 1}])))))
  (testing "a state a trigger waits for"
    (is (= [{:problem :unknown-state :at [:consequence :copy/a-lost-copy-is-no-longer-held] :attribute :copy/status :state :burnt}]
           (problems (with-item 0 :lexicon/consequences 0 #(assoc % :when '[:becomes ?c :copy/status #{:lost :burnt}]))))))
  (testing "the clock, and the action it brings"
    (is (= [{:problem :unknown-attribute :at [:clock] :attribute :clock/later}]
           (problems #(assoc % :clock :clock/later))))
    (is (= [{:problem :unknown-action :at [:scenario "a copy is lent and comes back" 2] :action :time/passes}]
           (problems #(dissoc % :clock)))))
  (testing "a view an actor sees"
    (is (= [{:problem :unknown-view :at [:actor :librarian] :view :desk/everything}]
           (problems #(update-in % [:actors 0 :sees] conj :desk/everything)))))
  (testing "a value schema an input draws from"
    (is (= :bad-schema
           (:problem (first (problems (with-item 0 :lexicon/actions 0 #(assoc-in % [:input 2 2] [:schema :no-such-value]))))))))
  (testing "a query an attribute is derived by"
    (is (= [{:problem :unknown-query :at [:attribute :hold/overdue?] :query 'hold/overdue}]
           (problems #(assoc-in % [:behaviour 1 :lexicon/queries] [])))))
  (testing "the entity a behaviour is beside"
    (is (= [{:problem :unknown-entity :at [:behaviour] :entity :magazine}]
           (problems #(assoc-in % [:behaviour 1 :lexicon/behaviour] :magazine))))))

(deftest every-declaration-has-its-shape
  (testing "a name declared twice"
    (is (= [{:problem :named-twice :what :actions :name :copy/lend}]
           (problems #(update-in % [:behaviour 0 :lexicon/actions] conj (get-in % [:behaviour 0 :lexicon/actions 0]))))))
  (testing "a query with both a where and cases"
    (is (= [{:problem :query-where-or-cases :at [:query 'copy/out]}]
           (problems (with-item 0 :lexicon/queries 0 #(assoc % :cases [{:case "x" :where []}]))))))
  (testing "a requirement with no refusal"
    (is (= [{:problem :requirement-holds-and-refusal :at [:requirement 'copy/on-the-shelf]}]
           (problems (with-item 0 :lexicon/requirements 0 #(dissoc % :refusal))))))
  (testing "an input that is not [key ?var domain]"
    (is (= [{:problem :bad-input :at [:action :copy/return] :wants "[[key ?var domain] ..]"}]
           (problems (with-item 0 :lexicon/actions 1 #(assoc % :input [[:copy 'c [:ref :copy]]]))))))
  (testing "an unknown effect, trigger or behaviour key"
    (is (= [{:problem :unknown-effect :at [:action :copy/lend] :effect [:explode '?c]}]
           (problems (with-item 0 :lexicon/actions 0 #(assoc % :effects '[[:explode ?c]])))))
    (is (= [{:problem :unknown-trigger :at [:consequence :copy/a-lost-copy-is-no-longer-held] :trigger [:whenever]}]
           (problems (with-item 0 :lexicon/consequences 0 #(assoc % :when [:whenever])))))
    (is (= [{:problem :unknown-key :at [:behaviour :copy] :key :lexicon/rules}]
           (problems #(assoc-in % [:behaviour 0 :lexicon/rules] [])))))
  (testing "a scenario step that is not [action input] or [action input :refused reason]"
    (is (= [{:problem :bad-step :at [:scenario "a copy is lent and comes back" 1] :step [:copy/lend {} :refused]}]
           (problems #(assoc-in % [:scenarios 0 :steps 1] [:copy/lend {} :refused])))))
  (testing "a domain key it does not take"
    (is (thrown? clojure.lang.ExceptionInfo (sut/domain toy/lending {:rules []})))))
