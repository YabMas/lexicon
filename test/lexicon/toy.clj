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
