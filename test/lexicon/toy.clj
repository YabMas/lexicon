(ns lexicon.toy
  "A toy vocabulary for the Lexicon tests, naming nothing of brian's: a
   library holds shelves, a shelf holds books, a book has an author and
   maybe an editor."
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

(defn view [selection] (lexicon/view vocab selection))

(defn thrown
  "The ex-info `f` throws, or nil when it returns."
  [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e e)))
