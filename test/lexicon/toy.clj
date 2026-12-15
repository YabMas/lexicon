(ns lexicon.toy
  "A toy vocabulary for the Lexicon tests: a library holds shelves, a shelf
   holds books, a book has an author and maybe an editor."
  (:require
   [lexicon.core :as lexicon]))

(def Library
  [:map
   [:library/id :int]
   [:library/name :string]])

(def Author
  [:map
   [:author/id :int]
   [:author/name :string]])

(def Shelf
  [:map
   [:shelf/id :int]
   [:shelf/label :string]
   [:shelf/library {:lexicon/ref :library :lexicon/parent true} :int]
   ;; nullable: a path through it yields nil, a nested view of it is :maybe
   [:shelf/curator {:lexicon/ref :author} [:maybe :int]]
   [:shelf/books {:lexicon/many :book/shelf :optional true} [:* :int]]])

(def Book
  [:map
   [:book/id :int]
   [:book/title :string]
   [:book/genre [:enum :novel :poetry]]
   [:book/shelf {:lexicon/ref :shelf :lexicon/parent true} :int]
   ;; two references to :author, so a path from :book to :author/name is
   ;; ambiguous and must be nested instead
   [:book/author {:lexicon/ref :author} :int]
   [:book/editor {:lexicon/ref :author} [:maybe :int]]
   [:book/published-at inst?]
   [:book/long? {:lexicon/derived [:book/title]} :boolean]])

(def vocab (lexicon/vocabulary [Library Author Shelf Book]))

;; Value shapes: what the lending desk knows that has no identity of its own.

(def Address
  [:map {:lexicon/value true}
   [:address/street :string]
   [:address/city :string]])

(def Patron
  [:map
   [:patron/id :int]
   [:patron/name :string]
   ;; a value shape is contained by being nested, as Malli nests any schema
   [:patron/address Address]
   [:patron/previous {:optional true} [:vector Address]]])

(def Loan
  "One line of the desk's ledger: appended, never found again by an id."
  [:map {:lexicon/value true}
   [:loan/book {:lexicon/ref :book} :int]
   [:loan/patron {:lexicon/ref :patron} :int]
   [:loan/event [:enum :out :back]]
   [:loan/at inst?]
   [:loan/note {:optional true} [:maybe :string]]
   [:loan/back? {:lexicon/derived [:loan/event]} :boolean]])

(def desk
  "The toy vocabulary with the lending desk's entity and value shapes."
  (lexicon/vocabulary [Library Author Shelf Book Patron Address Loan]))

(defn view [selection] (lexicon/view vocab selection))

(defn thrown
  "The ex-info `f` throws, or nil when it returns."
  [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e e)))

;; Behaviour: the copies on the shelves are lent and returned, and a patron
;; may hold copies that are out. Every condition here is carried, never read.

(def Copy
  [:map
   [:copy/id :int]
   [:copy/book {:lexicon/ref :book} :int]
   [:copy/status {:lexicon/lifecycle {:doc "lent and returned until it is lost"
                                      :initial #{:shelved}
                                      :edges {:shelved #{:lent :lost} :lent #{:shelved :lost}}
                                      :terminal #{:lost}}}
    [:enum :shelved :lent :lost]]
   [:copy/borrower {:lexicon/ref :patron :optional true} [:maybe :int]]
   [:copy/due {:optional true :doc "when it is due back"} :int]])

(def Hold
  [:map
   [:hold/id :int]
   [:hold/patron {:lexicon/ref :patron} :int]
   [:hold/status {:lexicon/lifecycle {:initial #{:waiting}
                                      :edges {:waiting #{:ready :cancelled} :ready #{:collected :cancelled}}
                                      :terminal #{:collected :cancelled}}}
    [:enum :waiting :ready :collected :cancelled]]
   ;; a stored reference to many, with its multiplicity: a waiting hold waits
   ;; for one copy or more, and no copy is waited for by two holds
   [:hold/copies {:lexicon/ref :copy :lexicon/card [1 :n] :lexicon/inverse [0 1]
                  :lexicon/while '[[?self :hold/status :waiting]]
                  :doc "the copies it waits for"}
    [:set :int]]
   ;; derived by a named query, which reads through the reference
   [:hold/overdue? {:lexicon/derived 'hold/overdue :optional true} :boolean]])

(def Clock
  [:map [:clock/id :string] [:clock/now :int]])

(def lending
  (lexicon/vocabulary [Library Author Shelf Book Patron Address Loan Copy Hold Clock]))

(def lending-views
  (lexicon/views lending {:desk/copy [:copy/id :copy/status :copy/due]
                          :desk/hold [:hold/id :hold/status {:hold/copies [:copy/status]}]
                          :reader/hold [:hold/id :hold/status]}))

(def CopyLife
  '{:lexicon/behaviour :copy
    :lexicon/doc "A copy is lent, returned and held for patrons."
    :lexicon/queries
    [{:name copy/out :doc "it is lent" :params [?c] :where [[?c :copy/status :lent]]}]
    :lexicon/requirements
    [{:name copy/on-the-shelf :doc "It is on the shelf." :params [?c] :refusal :not-shelved
      :holds [[?c :copy/status :shelved]]}
     {:name copy/held-for-nobody-else :doc "No ready hold is for someone else." :params [?c ?p]
      :refusal :held-for-another
      :holds [(not [?h :hold/copies ?c] [?h :hold/status :ready] (not [?h :hold/patron ?p]))]}
     {:name copy/lendable :doc "It may be lent to them." :params [?c ?p]
      :all [copy/on-the-shelf copy/held-for-nobody-else]}]
    :lexicon/actions
    [{:name :copy/lend
      :doc "The librarian lends a copy on the shelf to a patron."
      :by :librarian
      :input [[:copy ?c [:ref :copy]] [:patron ?p [:ref :patron]] [:days ?d [:schema [:enum 7 14]]]]
      :where [["clock" :clock/now ?now] [(+ ?now ?d) ?due]]
      :requires [(copy/lendable ?c ?p)]
      :moves {?c {:copy/status [:shelved :lent]}}
      :effects [[:set ?c :copy/borrower ?p] [:set ?c :copy/due ?due]]}
     {:name :copy/return
      :doc "A patron returns a copy they borrowed."
      :by #{:patron :librarian}
      :input [[:copy ?c [:ref :copy]]]
      :refusal :not-lent
      :cases [{:case "nobody waits for it: back on the shelf"
               :where [(not [?h :hold/copies ?c] [?h :hold/status :waiting])]}
              {:case "a hold waits for it: it is kept for that hold"
               :where [[?h :hold/copies ?c] [?h :hold/status :waiting]]
               :moves {?h {:hold/status [:waiting :ready]}}}]
      :moves {?c {:copy/status [:lent :shelved]}}
      :effects [[:retract ?c :copy/borrower] [:retract ?c :copy/due]]}]
    :lexicon/consequences
    [{:name :copy/a-lost-copy-is-no-longer-held
      :doc "A copy that is lost is taken out of every hold."
      :when [:becomes ?c :copy/status :lost]
      :where [[?h :hold/copies ?c]]
      :then [[:remove ?h :hold/copies ?c]]}
     {:name :copy/an-overdue-copy-is-chased
      :doc "When a copy's due date passes, its borrower owes it back."
      :when [:passes ?c :copy/due]}]
    :lexicon/obligations
    [{:name :copy/owes-returning
      :doc "A patron owes back every copy they borrowed."
      :actor :patron
      :whenever [[?c :copy/status :lent]]
      :owes [[:copy/return {:copy ?c}]]}]
    :lexicon/invariants
    [{:name :copy/lent-has-a-borrower
      :doc "A lent copy has a borrower."
      :about [?c :copy]
      :violation [[?c :copy/status :lent] [(missing? ?c :copy/borrower)]]
      :system :lent-without-borrower}]})

(def HoldLife
  '{:lexicon/behaviour :hold
    :lexicon/queries
    [{:name hold/overdue :doc "a ready hold not collected in time"
      :params [?h ?overdue]
      :cases [{:case "overdue" :where [[?h :hold/status :ready] [(identity true) ?overdue]]}]}]
    :lexicon/actions
    [{:name :hold/place
      :doc "A patron holds copies that are out."
      :by :patron
      :input [[:hold ?h [:mint :hold]] [:patron ?p [:ref :patron]] [:copies ?cs [:refs :copy]]]
      :requires []
      :effects [[:create ?h :hold {:hold/patron ?p :hold/status :waiting :hold/copies ?cs}]]}]})

(def Librarian
  '{:lexicon/actor :librarian
    :doc "Lends copies and takes them back."
    :sees [:desk/copy :desk/hold]})

(def Reader
  '{:lexicon/actor :patron
    :doc "Borrows, returns and holds copies."
    :sees [:reader/hold]
    :assumes {:copy/return {:doc "Returns only a copy they borrowed."
                            :holds [[?c :copy/borrower _]]}}})

(def lent-and-returned
  '{:lexicon/scenario "a copy is lent and comes back"
    :steps [[:copy/lend {:copy 1 :patron 1 :days 7}]
            [:copy/lend {:copy 1 :patron 2 :days 7} :refused :not-shelved]
            [:time/passes {:by 3}]
            [:copy/return {:copy 1}]]
    :then [[[1 :copy/status :shelved]]]})

(def lending-domain-decl
  {:behaviour [CopyLife HoldLife]
   :actors [Librarian Reader]
   :scenarios [lent-and-returned]
   :views lending-views
   :values {:days [:enum 7 14]}
   :clock :clock/now})

(def lending-domain (lexicon/domain lending lending-domain-decl))
