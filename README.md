# Lexicon

Lexicon declares a domain's vocabulary: its entities, the attributes they
may carry and the references between them. On top of that vocabulary it
declares the views a use of an entity requires and the changes a command
may make, and the conditions over it that say who may read what. It is
Malli and EQL, with a few namespaced properties for what those notations
have no word for, and one small condition language spelled as honeysql is.
It names no table and runs no query.

Three namespaces, each written only in what the ones before it provide:

| namespace | holds |
|---|---|
| `lexicon` | the vocabulary, views, changes and value codecs |
| `lexicon.conditions` | the condition language: its normal form, its partial evaluation, and its meaning (`holds?`) |
| `lexicon.guards` | guards as data, and where a read of a view decides them: a plan, as data |

It requires nothing but Malli, and knows no store.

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
3. **Only stored attributes are state.** Relations (the inverse of a
   reference) and derived attributes are derivations, and declare what they
   are derived from.
4. **A view is a derived relation evaluated whole.** It is read in one
   query and never navigated at runtime: no lazy loading, no per-field
   resolver.
5. **A change is what a command may set, as a schema.** Lexicon specifies
   and encodes it; it never performs it. The caller's own named write
   applies it.
6. **Sum types play a role at both levels.** The vocabulary says which kinds
   exist; a view says which kind a use gets. How storage tells kinds apart
   is not Lexicon's. Only kinds (`:lexicon/kinds`) are built so far.
7. **One notation of its own, spelled as the standard one is.** Malli for
   shapes, EQL for selections. Conditions are Lexicon's, because a guard
   and a filter need one defined meaning (two-valued, nil a value) that
   honeysql, which means whatever SQL makes of it, does not give; they
   keep honeysql's operators. A read's `:where`, and a view's own on a
   relation, is a condition. Properties only for references, relations, derived
   attributes and kinds; any other property is the caller's.

## Notation

An entity is a Malli `:map` whose keys share one namespace, the entity's
name, with an id key `<name>/id`:

```clojure
[:map
 [:group/id :int]
 [:group/name :string]
 [:group/organization {:lexicon/ref :organization :lexicon/parent true} :int]
 [:group/timeframe {:lexicon/ref :group-timeframe} [:maybe :int]]
 [:group/members {:lexicon/many :group-member/group :optional true} [:* :int]]
 [:group/dated? {:lexicon/derived [:group/timeframe]} :boolean]]
```

| property | means |
|---|---|
| `:lexicon/ref e` | an id of entity `e`: a to-one reference |
| `:lexicon/parent true` | on at most one reference: the entity containing this one |
| `:lexicon/many k` | a relation: the entities whose reference `k` names this one; the repetition (`:*`, `:+`, `:?`, `:repeat`) is its cardinality |
| `:lexicon/derived [ks]` | computed from `ks`, attributes of the same entity; never stored |
| `:lexicon/kinds m` | a value naming one of a fixed set of kinds, described by `m` |

A view is an EQL vector over the vocabulary, compiled into a Malli map
schema:

```clojure
(view [:group/id :group/name
       :organization/name                                   ; through the one reference to it
       {'(:group/members {:order-by [:group-member/id] :limit 5})
        [:group-member/account]}])                          ; a relation, nested
```

A view may also read a decision, whether a condition holds of the entity,
under a key of its own: `'(::open? {:holds c})`. A store compiles `c`;
the view only carries it. Guard plans are made of them.

A change is the stored attributes a command may set: a closed map, each key
optional.

```clojure
(change [:group/name :group/timeframe])
```

## API

| function | |
|---|---|
| `vocabulary` | the checked vocabulary of a list of entity schemas |
| `entities`, `entity-named`, `attribute-of`, `reach`, `graph` | the vocabulary read back as data |
| `view`, `view?`, `root-of`, `items-of` | views, and what one selects as data |
| `change`, `change-of` | changes |
| `decoder`, `encoder` | plain values ↔ view and change values, checked |
| `transformer` | the Malli transformer they run, for a codec to compose |
| `receiver` | a hand-written read's row as a view value |
| `conditions/normalize`, `conditions/fold` | a condition rewritten into the one form every reader of it takes (crossings explicit, constants folded, nil compared with `:=`), refusing what the vocabulary does not allow; and what its parameters decide alone, evaluated |
| `conditions/holds?`, `conditions/reads` | the meaning of a condition over a value, and what the value must hold |
| `conditions/lift`, `conditions/arms` | a condition moved along references, and split into its arms |
| `guards/plan`, `guards/refusals`, `guards/shown`, `guards/outcome` | a view read for one reader, as data; its decisions read as refusals; the value without them; what the read gave the reader |
| `guards/admits`, `guards/guard-of`, `guards/fold` | a list's condition; which guard decides an entity; guards folded for one reader |
| `guards/positions` | where a write is decided: the instances a reader must be admitted to |
| `guards/check` | guards held to the vocabulary and a closed set of actions, where they are defined |
| `guards/union` | guards stated in parts, joined: an entity several name is guarded by any of their arms |

## Reading and writing through a store

Lexicon specifies; a store reads and writes. What a store needs is all
data:
- **a view:** `root-of` and `items-of`, the same EQL tree as the view's
  selection, each item saying whether it is the root's own attribute, one
  reached through a reference (`:via`), a nested reference or a nested
  relation (`:join`, the child's reference back, and `:params`);
- **the vocabulary:** `entity-named`, `attribute-of` and `reach`, for what
  each key is;
- **values:** `decoder` turns the plain value a store reads, keyed by
  attribute, into the view's value and checks it; `encoder` checks a
  change's value and turns it into plain data to write. Both take a
  `codec`, attribute to a Malli decoder or encoder, for what a store
  represents its own way (a timestamp as json text, say); a codec replaces
  `transformer` at its attribute, so it composes it after its own step.

A store whose own queries are EQL composes with a view by renaming keys,
attribute to whatever it stores the attribute as, and back on the rows. No
mapping library sits between them: the application holds the rename.

## Reading for a reader

A view says what a use requires; it says nothing about who may read it.
A guard says that, as a condition over the vocabulary's attributes
(`lexicon.conditions`):

```
c := true | false | [:and c..] | [:or c..] | [:not c]
   | [:= k x] | [:< k x] | [:<= k x] | [:> k x] | [:>= k x]
   | [:in k xs] | [:some k c]
x := a literal | [:param p]
```

`k` is an attribute of the entity, or of one a single reference reaches
from it; `[:some k c]` crosses a reference or a relation and holds when
something there meets `c`. The meaning is two-valued, whoever evaluates
it: a literal nil is a value, and a parameter bound to nil equals nothing.
An `:in` may take its values from a parameter, `[:in k [:param p]]`, a
collection bound whole, of which nil is never a member. A condition may
also test a parameter, `[:= [:param :role] "admin"]`: `fold` evaluates
that for one reader before `normalize` rewrites the rest. What is folded
changes a rule's shape; what stays a parameter changes only a value. Fold
by parameters with few known values (a role), and the guards any reader
is decided under are one of a few a caller can make, check and plan for
when its views are defined.

Guards are data, one per guarded entity (`lexicon.guards`):

```clojure
{:org {:criteria {:view [:or [:= [:param :role] "operator"]
                             [:some :org/admins [:= :admin/account [:param :reader]]]
                             [:= :org/public true]]
                  :edit [:some :org/admins [:= :admin/account [:param :reader]]]}}
 :team {:contained true}}
```

An entity the guards do not name is not guarded, and no view reaching it
can be read for a reader. `{:contained true}` states that an entity is its
container's: whoever may do a thing to an org may do it to its teams.

Guards may be stated in parts and joined with `union`: each part beside
the entity it guards, and an arm that crosses to another entity where
that one is declared. An entity several parts name admits whoever any of
their criteria admit.

The one rule is read two ways:

- **A read that names what it reads** (`plan`): the plan's view is the
  view with a decision (`'(k {:holds c})`) wherever a guard decides, one
  per action. A store reads value and decisions in one query, evaluating
  each condition itself, and `refusals` reads them: the first position
  that does not hold, by value path and never by id, with the rule that
  did not hold there. Nothing is dropped
  or read as nil; `shown` gives the value without its decisions. An
  action named `{:of-root as}` is decided on the root's guard alone: what
  else the reader may do to the instance read.
- **A list** (`admits`): the condition is its filter, lifted along the
  containment for what a guarded entity contains. A list asks which roots
  the reader may see, so the rows it returns are the answer, and counts
  and pages are of what it admits.

A write is decided by the same rule, as point reads: `positions` names
the instances to decide, the one changed, the container something is
created in, and both for a move.

Both are evaluated by the store, so there is one evaluator in production;
`holds?` is the meaning a store's evaluator is tested against.

Which guard decides, and where:

- **Containment is stated.** An entity with criteria is decided by them.
  One stated as contained is decided by the guard of the container its
  parent reference names. One the guards do not name is not guarded.
- **Every position where a view enters an entity is a decision** of that
  entity's guard: the root, each nested reference and relation, and each
  attribute read through a reference (a path), which is decided on the
  row it is read from, across that reference.
- **A plan leaves out the decisions that would repeat one already made:**
  a step up a parent reference or down a relation joined on one, between
  positions one guard decides, reaches the same container, so its rule
  holds of both or of neither. `(plan .. {:decide :every})` leaves none
  out and gives the same answers; it is what the pruned plan is held to.

A decision is read under a key its position and action give, so a plan is
the same data for every reader whose folded guards are the same, and a
store compiles it once. `check` holds guards to the vocabulary and a
closed set of actions, for a caller to run where its guards are defined.

## Use

1. Declare each entity as a Malli map and build one vocabulary from them.
2. Declare views and changes over it where the commands that use them
   live.
3. Read a view through your store, renaming its items into the store's
   query and the rows back, then `decoder`; write a change by `encoder`,
   then renaming its keys.

## Further reading

- [`DECISIONS.md`](DECISIONS.md) and [`OPEN-QUESTIONS.md`](OPEN-QUESTIONS.md).
- Wlaschin, *Domain Modeling Made Functional* (2018): the reading of DDD
  this library follows.
- Hickey, *Maybe Not* (2018): the schema/select split behind entities and
  views.
