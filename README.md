# Lexicon

Lexicon declares a domain's vocabulary: its entities and value shapes, the
attributes they may carry and the references between them. On top of that
vocabulary it declares the views a use requires. It is Malli and EQL, with
a few namespaced properties for what those notations have no word for.

**Lexicon declares and never evaluates.** It checks that a declaration is
well-formed over the vocabulary and reads declarations back as plain data.
It reads no value from anywhere, decides no condition, writes nothing,
names no table and runs no query.

It also declares what may be done with the words: the lifecycles of its
attributes, and beside each entity its queries, requirements, actions,
consequences, obligations and invariants, then the actors and scenarios of
the domain. Lexicon carries every condition in them unread and checks only
that the words they name exist.

It is one namespace, `lexicon.core`, which requires only `malli.core`. It
runs on JVM Clojure and on babashka; the oldest Malli it is tested against
is 0.16.4.

## Where it comes from

Lexicon takes a functional reading of Domain-Driven Design (Wlaschin,
*Domain Modeling Made Functional*):
- the ubiquitous language;
- parse, don't validate;
- illegal states made unrepresentable;
- a command as the unit of work.

Lexicon is where that language is written down as data. In the three-schema
architecture (ANSI-SPARC) the vocabulary is the conceptual schema and the
views are the external schemas. The internal schema, how the data is
stored, is not Lexicon's.

## Principles

1. **The attribute is the unit of meaning:** a qualified keyword with a
   value schema, global to the vocabulary.
2. **An entity says what *may* be known; a view says what one use
   *requires*.** That is Hickey's *Maybe Not*, and spec2's schema/select.
   A value shape says the same of what has no identity.
3. **Only stored attributes are state.** Relations (the inverse of a
   reference) and derived attributes are derivations, and declare what they
   are derived from.
4. **A view is a derived relation, taken whole.** Whoever reads one reads
   it in one query and never navigates it at runtime: no lazy loading, no
   per-field resolver. Lexicon says what the view is; it does not read it.
5. **Sum types play a role at both levels.** The vocabulary says which kinds
   exist; a view says which kind a use gets. How storage tells kinds apart
   is not Lexicon's. Only kinds (`:lexicon/kinds`) are built so far.
6. **No notation of its own.** Malli for shapes, EQL for selections.
   Properties only for
   references, multiplicity, relations, derived attributes, kinds,
   lifecycles and value shapes; any other property is the caller's.
7. **A condition is carried, never read.** A view may hold a condition (a
   relation's `:where`, a decision). Lexicon keeps it as written. It does
   not check that it is well-formed, and gives it no meaning; whoever
   evaluates it does both.
8. **The library knows no code.** It says what the words are and what a
   view reads, as data. Which code touches what is not its to say.

## Notation

An entity is a Malli `:map` whose keys share one namespace, the entity's
name, with an id key `<name>/id`:

```clojure
(def Shelf
  [:map
   [:shelf/id :int]
   [:shelf/label :string]
   [:shelf/library {:lexicon/ref :library :lexicon/parent true} :int]
   [:shelf/curator {:lexicon/ref :author} [:maybe :int]]
   [:shelf/books {:lexicon/many :book/shelf :optional true} [:* :int]]
   [:shelf/full? {:lexicon/derived [:shelf/label]} :boolean]])
```

| property | on | means |
|---|---|---|
| `:lexicon/ref e` | an entry | an id of entity `e`: a to-one reference; on a Malli collection of ids (`[:set :int]`), a stored reference to many |
| `:lexicon/card [lo hi]` | a reference | how many values one entity holds; `hi` a number or `:n` |
| `:lexicon/inverse [lo hi]` | a reference | how many entities hold one target |
| `:lexicon/while c` | a reference | when its multiplicity applies; a condition, carried as written |
| `:lexicon/parent true` | an entry | on at most one reference: the entity containing this one |
| `:lexicon/many k` | an entry | a relation: the entities whose reference `k` names this one; the repetition (`:*`, `:+`, `:?`, `:repeat`) is its cardinality |
| `:lexicon/derived [ks]` | an entry | computed from `ks`, attributes of the same entity; never stored |
| `:lexicon/derived q` | an entry | derived by the domain's query `q`, `(q ?self ?value)`, which may read anything |
| `:lexicon/kinds m` | an entry | a value naming one of a fixed set of kinds, described by `m` |
| `:lexicon/lifecycle m` | an enumerated entry | how its value moves: `{:initial #{..} :edges {from #{to ..}} :terminal #{..}}` |
| `:lexicon/value true` | the map | a value shape: no identity, so no id key |

A lifecycle names only values of its attribute's enumeration, has an
initial state, and has no edge out of a terminal state. A multiplicity is
only on a reference, and a reference to one holds at most one value:

```clojure
(def Hold
  [:map
   [:hold/id :int]
   [:hold/status {:lexicon/lifecycle {:initial #{:waiting}
                                      :edges {:waiting #{:ready :cancelled} :ready #{:collected :cancelled}}
                                      :terminal #{:collected :cancelled}}}
    [:enum :waiting :ready :collected :cancelled]]
   [:hold/copies {:lexicon/ref :copy :lexicon/card [1 :n] :lexicon/inverse [0 1]
                  :lexicon/while '[[?self :hold/status :waiting]]}
    [:set :int]]])
```

A value shape is the same map for what has no identity: a line of a
ledger, an address, a measurement. It is marked on the map, and has no id
key:

```clojure
(def Address
  [:map {:lexicon/value true}
   [:address/street :string]
   [:address/city :string]])

(def Loan
  [:map {:lexicon/value true}
   [:loan/book {:lexicon/ref :book} :int]
   [:loan/event [:enum :out :back]]
   [:loan/at inst?]])
```

Its keys are attributes of the vocabulary as an entity's are. It may hold
values, derived values, kinds and references to entities. Nothing refers
to it, and it has no parent and no relation: it is contained the way Malli
contains any schema, by being nested in the attribute that holds it.

```clojure
(def Patron
  [:map
   [:patron/id :int]
   [:patron/address Address]
   [:patron/previous {:optional true} [:vector Address]]])
```

The vocabulary reads that as `:patron/address` embedding `:address`, and
checks that the shape nested is the one declared.

A vocabulary is built from an explicit list of both, and checked as a
closed graph:

```clojure
(def vocabulary (lexicon/vocabulary [Library Author Shelf Book Patron Address Loan]))
```

A view is an EQL vector over the vocabulary, compiled into a Malli map
schema. It is rooted at an entity or at a value shape:

```clojure
(def view (partial lexicon/view vocabulary))

(view [:shelf/id :shelf/label
       :library/name                                    ; through the one reference to it
       {'(:shelf/books {:order-by [:book/id] :limit 5})
        [:book/title]}])                                ; a relation, nested

(view [:loan/event :loan/at :book/title])               ; a value shape's view
```

A view may carry a condition, in two places: a relation's `:where`, and a
decision, `'(::open? {:holds c})`, which reads as a boolean under a key
that is no attribute. Both are opaque data to Lexicon. It checks where
they stand (a `:where` on a relation, a decision under a key of its own)
and nothing of what they say: `[:no-such-operator :no/attribute]` is
carried as faithfully as a condition that means something. Whoever
evaluates a view's conditions defines their language and checks them.

## Behaviour

What may be done with the words is declared beside the entity whose
lifecycle it moves, as one literal map per entity, recognized by its
`:lexicon/behaviour` key. Its items are maps with plain keys, as Malli's
properties are:

```clojure
(def CopyLife
  '{:lexicon/behaviour :copy
    :lexicon/requirements
    [{:name copy/on-the-shelf :doc "It is on the shelf." :params [?c] :refusal :not-shelved
      :holds [[?c :copy/status :shelved]]}]
    :lexicon/actions
    [{:name :copy/lend
      :doc "The librarian lends a copy on the shelf to a patron."
      :by :librarian
      :input [[:copy ?c [:ref :copy]] [:patron ?p [:ref :patron]]]
      :requires [(copy/on-the-shelf ?c)]
      :moves {?c {:copy/status [:shelved :lent]}}
      :effects [[:set ?c :copy/borrower ?p]]}]
    :lexicon/consequences
    [{:name :copy/a-lost-copy-is-no-longer-held
      :doc "A copy that is lost is taken out of every hold."
      :when [:becomes ?c :copy/status :lost]
      :where [[?h :hold/copies ?c]]
      :then [[:remove ?h :hold/copies ?c]]}]
    :lexicon/obligations
    [{:name :copy/owes-returning
      :doc "A patron owes back every copy they borrowed."
      :actor :patron
      :whenever [[?c :copy/status :lent]]
      :owes [[:copy/return {:copy ?c}]]}]})
```

| key | holds |
|---|---|
| `:lexicon/queries` | `{:name sym :params [?v ..] :where clauses}`, or `:cases [{:case :where} ..]`, labelled answers |
| `:lexicon/requirements` | `{:name sym :params :refusal kw :holds clauses}`, or `:all [requirement ..]`, a group in order |
| `:lexicon/invariants` | `{:name :about [?v entity] :violation clauses :system kw}` |
| `:lexicon/actions` | `{:name :by :input [[key ?v domain] ..] :where :requires [(r arg ..) ..] :moves :effects :cases :refusal}` |
| `:lexicon/consequences` | `{:name :when trigger :where :moves :then [effect ..] :order}` |
| `:lexicon/obligations` | `{:name :actor :whenever clauses :owes [[action {input-key term}] ..]}` |

An input's domain names the domain's values directly: `[:ref e]`,
`[:maybe-ref e]`, `[:mint e]`, `[:refs e]`, `[:pairs e]`, `[:one-of
attribute]`, or `[:schema s]` with `s` written in the vocabulary's words
(`[:schema :copy/due]`) and the domain's named values.

Actors and scenarios are literal maps too:

```clojure
(def Reader
  '{:lexicon/actor :patron
    :sees [:reader/hold]                                    ; named views
    :assumes {:copy/return {:doc "Returns only a copy they borrowed."
                            :holds [[?c :copy/borrower _]]}}})

(def lent-and-returned
  '{:lexicon/scenario "a copy is lent and comes back"
    :steps [[:copy/lend {:copy 1 :patron 1}]
            [:copy/lend {:copy 1 :patron 2} :refused :not-shelved]
            [:time/passes {:by 3}]
            [:copy/return {:copy 1}]]
    :then [[[1 :copy/status :shelved]]]})

(def lending-domain
  (lexicon/domain vocabulary {:behaviour [CopyLife HoldLife] :actors [Librarian Reader]
                              :scenarios [lent-and-returned] :views desk-views
                              :values {:days [:enum 7 14]}
                              :clock :clock/now}))
```

A domain with a `:clock`, an attribute holding the time now, has one
action it does not declare, `:time/passes`, whose input `:by` moves the
clock forward; a scenario may take it, and a `[:passes ?e attribute]`
trigger is read against it.

**Every condition is carried, never read.** A `:where`, `:holds`,
`:violation`, `:whenever`, a scenario's `:then` and a `:lexicon/while` are
kept as written; `[[?x :no/such 1] (launch!)]` is carried as faithfully as
a condition that means something. `domain` checks only the words named in
structural slots (an effect's attribute, an input's entity, a move's
states and edge, a requirement called and its arity, an actor, an action
and its input keys, a view, a trigger's state) and each declaration's
shape, and throws with every problem it found. Whoever evaluates the
domain gives its conditions a meaning: `verdict/` does.

## API

All of `lexicon.core`:

| function | |
|---|---|
| `vocabulary` | the checked vocabulary of a list of entity and value shape schemas; optionally named, and using other vocabularies whose entities it may refer to |
| `name-of`, `uses` | a vocabulary's name and the vocabularies it uses |
| `entities`, `value-shapes`, `entity-named`, `shape-named`, `attribute-of` | the vocabulary read back, with its schemas |
| `registry` | the attributes, and any named views, as a Malli registry: each name to its schema, so a schema is written in the vocabulary's words |
| `reach` | the one reference of a shape that reaches another entity's attribute |
| `graph` | the entities and the references between them |
| `describe` | the whole vocabulary as plain EDN: every entity and value shape, every attribute with its kind (`:stored`, `:derived`, `:ref`, `:many`), reference targets, parents, embedded value shapes |
| `view`, `view?`, `root-of`, `items-of` | views, and what one selects as a tree |
| `views` | views by name: a map from a qualified keyword, named for the use that takes the view, to its selection |
| `describe-view` | what a view reads as plain EDN: its root, every attribute it selects at any depth, the references it crosses, the entities it reaches |
| `domain` | the checked domain of a vocabulary: behaviour beside its entities, actors, scenarios |
| `vocabulary-of`, `describe-domain` | a domain's vocabulary, and the whole domain as plain data, each declaration with the entity it is beside |

## Reading the declarations as data, and from source

A tool that draws the domain, or traces which code reads which attribute,
needs the declarations without knowing the library's insides.

**Loaded**, `describe` and `describe-view` give everything as plain data:

```clojure
(lexicon/describe vocabulary)
;; {:entities {:shelf {:id :shelf/id
;;                     :parent :library
;;                     :attributes [{:key :shelf/id :kind :stored :optional? false :schema :int}
;;                                  {:key :shelf/library :kind :ref :to :library :parent? true ..}
;;                                  {:key :shelf/books :kind :many :to :book :join :book/shelf :min 0 :max nil ..}
;;                                  ..]}
;;             ..}
;;  :values {:address {:attributes [..]} ..}}

(lexicon/describe-view (view [:loan/event :book/title]))
;; {:root :loan :attributes [:loan/event :book/title] :crossed [:loan/book]
;;  :entities [:loan :book] :items [..]}
```

**From source, never loaded**, the notation is what a reader has, so a
project that wants to be read this way keeps to these spellings:

- A value shape is recognized from its form alone: a `:map` whose
  properties hold `:lexicon/value true`.
- An entity is recognized by its form (qualified keys in one namespace,
  one of them `<name>/id`) and made certain by being in the list a
  `vocabulary` call is given. Write that list as a literal vector of the
  vars holding the schemas, and each schema as a literal `def`.
- A view is a call of the view maker. Close the library over the
  vocabulary exactly as above, `(def view (partial lexicon/view
  vocabulary))`: a reader finds that `def` and so knows the maker.
- Write a view's selection as a literal vector. A view spliced into
  another by its var is still readable; a selection assembled by code is
  not.
- Attribute identity is certain only inside a declared view. A qualified
  keyword elsewhere in a codebase that reads like an attribute may be an
  older key that happens to be spelled the same; in the application this
  library came from, most such mentions were.

None of this is enforced: see OPEN-QUESTIONS.md, "Declarations a tool can
find from source".

## Verdict

`verdict/` evaluates what Lexicon declares. It gives the behaviour a
domain carries its meaning (conditions are Datalog), executes it into a
predicted world, and holds a system to it with generated steps. It is a module of its own, kept
in this repository while it is an experiment, and the library never
requires it. See [`verdict/README.md`](verdict/README.md).

## What is not here

The application this library grew in builds more on the same vocabulary:
changes (what a command may set), codecs (plain values to and from a
view's values), a condition language with a defined meaning, and guards
(who may read or change what, decided where a view enters an entity).
They are written on this vocabulary and are not part of it. They stay in
that application, which is their one user; see DECISIONS.md, 2026-11-17,
"Lexicon declares and never evaluates".

## Use

1. Declare each entity and value shape as a Malli map and build one
   vocabulary from them.
2. Declare views over it where the code that uses them lives, each under
   a name: a qualified keyword whose namespace is the use taking it. A
   view is a Malli schema, so a value can be validated against it.

   ```clojure
   (def desk (lexicon/views vocabulary {:desk/shelf-label [:shelf/id :shelf/label]}))
   ```
3. Write a function's signature in the same words: an attribute where
   one value passes, a view where a shape does. With `registry` merged
   over Malli's own schemas, that signature is a Malli schema, and it is
   data: no var is named in it, so it reads the same in the code, in a
   design written about the code, and to a tool reading either.

   ```clojure
   (def options {:registry (merge (m/default-schemas) (lexicon/registry vocabulary desk))})
   (m/schema [:=> [:cat :shelf/id] :desk/shelf-label] options)
   ```
   To write it where a function is defined (`malli.experimental/defn`),
   the words must resolve in Malli's default registry by then.
   `lexicon.install` does that, and is the only part that touches a
   global: `(install/vocabulary! vocabulary)` where the vocabulary is
   declared, `(install/views! desk)` before the first function of a
   namespace declaring views.
4. Read the declarations back as data (`describe`, `describe-view`,
   `root-of`, `items-of`) to do with them what the library does not:
   read a store, draw the domain, trace which code reads what.

Tests: `clojure -M:test` on JVM Clojure, `bb test` on babashka.

## Further reading

- [`DECISIONS.md`](DECISIONS.md) and [`OPEN-QUESTIONS.md`](OPEN-QUESTIONS.md).
- Wlaschin, *Domain Modeling Made Functional* (2018): the reading of DDD
  this library follows.
- Hickey, *Maybe Not* (2018): the schema/select split behind entities and
  views.
