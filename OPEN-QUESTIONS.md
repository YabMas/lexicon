# Lexicon: open questions

Each says what is undecided and what would decide it. When one is settled it
moves to DECISIONS.md.

## Aggregates

`:lexicon/parent` means "contained in", not "the boundary of a consistency
unit". A chain of parents can run from the smallest entity to the largest,
and taking it as the aggregate makes the top of the chain the root of
everything. An aggregate would be one more declaration, for instance
`{:lexicon/aggregate :library}` on its members.

From that declaration a lot follows:
- table ownership, through the bindings;
- a ratchet on writes that cross aggregates;
- a context map generated from the references that cross them;
- checks on merge and erasure, from every reference to an entity.

Decided by: a domain that proposes an aggregate per entity, and the
declaration that would state it.

**Settled 2026-11-17**, and not by a declaration: aggregates, bounded
contexts and context maps are not the library's. They need to know which
code touches what, which Lexicon refuses to know. They belong to a layer
built on the vocabulary; whether that layer declares them, derives them
from code, or both is its own question and stays open there. See
DECISIONS.md, "no aggregates, contexts or context maps in the library"
and "where aggregates are stated is not this library's to say". The text
above is kept for what it proposed.

## Sum types at the entity level

`:lexicon/kinds` names kinds but does not give each kind its own attributes.
An entity whose kinds carry different attributes needs that: the vocabulary
declares the cases, the store says how it tells them apart (a
discriminator, or a table per kind), and a view over all of them is a Malli
`:multi`.

Decided by: the first entity whose kinds need attributes of their own.

The case that will press it (2026-11-17): a ledger of typed entries, as
an agent tool keeps. Every line has the same few attributes (when, by
whom, about what) and a type; each type then carries attributes of its
own. Today that is declarable only as one value shape whose kind-specific
attributes are all optional, with `:lexicon/kinds` naming the types,
which says nothing of which attributes go with which kind; or as one
value shape per type, which loses that they are lines of one ledger.
Value shapes make the question sharper than entities did, since a ledger
has no table to hide the split in.

Decided by: that ledger declared, and the first view that needs "the
lines of kind k, with k's attributes".

## Declarations a tool can find from source

A tool that reads source without loading it recognizes a value shape
from its form (the `:lexicon/value` property). For the rest it has to be
told two things, or rely on spellings nothing enforces:

- **Which maps are entities.** The form of an entity (qualified keys in
  one namespace, one named `id`) is also the form of other schemas. What
  makes one an entity is being in the list `vocabulary` is given, and a
  tool can read that list if it is a literal vector of vars, each a
  literal `def`. Where the list is assembled by code, it cannot.
- **Which calls declare views.** A caller closes `view` over its
  vocabulary under a name of its own. Spelled `(def view (partial
  lexicon/view vocabulary))`, a tool can find the maker; spelled any
  other way, it must be told. A selection that is not a literal (4 of 90
  in the first application: a var, or one assembled by code) is opaque
  either way.

Proposed, not built:

1. An explicit `{:lexicon/entity true}` on entity maps, optional at
   first, checked against the id key. It would make every declaration
   recognizable from its form alone, at the cost of saying twice what the
   id key says (rejected for that reason on 2026-11-17, and before that
   as "a separate marker for ids").
2. `view` refusing a selection that names nothing literal is not
   possible for a function, which never sees the form. A macro could,
   and would also record where the view was declared; it would be
   Lexicon's first macro and a helper for what a convention does.
3. Leaving it a convention, stated in the README, and having the tool
   report the declarations it could not read.

Not proposed: a registry that declarations add themselves to. Rejected
2026-10-28, and it would only help a tool that loads the code.

Decided by: the second codebase read this way, and how many of its
declarations the conventions miss.

## Selecting part of a value shape

A view selects an attribute embedding a value shape whole. *Maybe Not*
says a use should name what it requires at every depth: `{:patron/address
[:address/city]}`. That is a new kind of item (nested, with no reference
and no join), and a store would have to know how to read part of a value
it may hold as one column.

Decided by: the first view that needs part of an embedded value shape,
and whether its reader has a store.

## A value shape as the target of a relation

A value shape may refer to an entity (a ledger line names the run it
belongs to), but no entity may declare the relation back
(`:lexicon/many` joining on a value shape's reference is refused), and a
value shape has no parent. So "this run, with its lines" is not a view;
the lines are either nested in an attribute of the run, or read on their
own.

Allowing it is a small change here (a relation's target would be any
shape). What is undecided is what it means for whoever reads such a
view from a store, which may have no way to address a row without an
id.

Decided by: a ledger that has to be read nested under what it is about.

## Questions verdict raised

Verdict (DECISIONS.md, 2026-12-13) was first held to nido's core, and
that run is where these came from. Some ask the vocabulary for something
new, and the others are verdict's own.

### A stored reference to many

A reference is to-one, and to-many is only ever the inverse of one
(`:lexicon/many`). An operator ask that binds a SET of calls had to be
declared the other way round, each call naming the ask that binds it. So a
closed ask loses its binds, and "no call is bound twice" cannot be stated.

Decided by: a second vocabulary that needs a to-many fact a relation cannot
say.

### A derived attribute reading through a reference

`:lexicon/derived` lists attributes of the same entity. A unit's
`session-want` depends on its workstream's `closed?` and could not say so.

Decided by: whether a reader of `:derived` (a store, fukan) needs to know
the reads across a reference.

### An input key that is a domain attribute

An operation's input is a value shape, and a value shape's keys are its
own. So an input carrying a unit's goal copies `:unit/goal`'s schema as
`:open-unit/goal`, and nothing keeps the two schemas the same.

Decided by: the first time a copied schema drifts, or a second consumer
declaring many operations.

### Should a system be held to its actors' promises?

`:operation/assumes` is what an actor promises (control reports a session
stop only when one is owed). Verdict honours it and never checks the
system against it. The system's own idea of what is owed (nido's
`sessions-owed`) could be checked against the declared assumption, or be
derived from it.

### Frame conditions

An `ensures` says what an operation changes, never what it leaves alone,
so a system changing more than it declares passes. A frame (everything not
named is unchanged), or a declared footprint the harness compares worlds
outside of, would catch that.

### Nil and a parameter

A parameter bound to nil equals nothing, so "the given unit, or none" is
`[:or [:= [:param p] nil] [:some ..]]`. That is consistent with the store's
two-valued meaning, but verbose where an input may be nil.

### Where operations and invariants are declared

They are verdict's declarations today. Read from source like any Lexicon
declaration, they could equally be the vocabulary's: what may be done to
an entity is as much its language as what it may hold. Moving them into
the core would leave their meaning, conditions included, in verdict.

Decided by: when verdict settles (DECISIONS.md, 2026-12-13, "Revisit
when").

## Kept for reference: questions of the store-facing layer

The questions below are about changes, codecs, conditions and guards,
which are not part of this library (DECISIONS.md, 2026-11-17, "Lexicon
declares and never evaluates"). They belong to the layer the application
keeps and are open there. They are kept here as they stood, so that they
travel with the decisions that raised them until that layer has a home of
its own; nothing in this library will settle them. Namespaces they name
(`lexicon.conditions`, `lexicon.guards`, `row`) are that layer's.

### Changes that cannot skip coercion

`row` checks and encodes a change, but a named write can still be called with
a hand-built column map. A write that takes a change value and runs `row`
itself would make the coercion impossible to skip. Inserts also need keys an
update leaves optional.

Undecided: whether a change distinguishes insert from update, and whether
named writes take changes rather than columns.

### The vocabulary below views and conditions

A view's `:where` is a condition, but `lexicon/view` cannot normalize it:
conditions are written in the vocabulary, which is in `lexicon.core` with
the views, and the core requires nothing of the store-facing layer. Whoever compiles a view normalizes its `:where`, so one the
vocabulary does not allow fails at compile and not where the view is
defined.

Decided by: a view with a `:where` that fails late, or a second thing
views need from conditions.

### Lists rooted below the guard

A list of what a guarded entity contains ("every team in an org this reader
may see") can lift the guard's criteria along the containment (nested
existence), or list the guarded roots first and descend from them. Each
was slower in one measured case: the lift for a reader with few roots, the
descent for a reader with many.

Decided by: the first such list at real size, with its plan measured for
both kinds of reader.

### A page of a list a rule admits millions to

A list's condition can be read two ways by a store, and neither pages
well at every size. Each arm read on its own and the rows united finds
few rows among many fast, but reads every admitted row before it can
take a page. The condition as one filter, in the order asked for, stops
at a page where admitted rows are dense in that order and walks past
millions where they are sparse. Limiting each arm before uniting them
was measured and was no faster: a store still read each arm whole. A
count is the size of what it counts either way.

What makes such a page fast is the caller's own narrowing (the rows of
one container) and an index serving it in the order asked for, which is
the store's to have and not a rule's to say.

Decided by: a list a caller needs paged at that size, measured with its
own narrowing on data of real size.

### A rule decided once for a whole relation

A guard reached inside a relation decides once per row. Where one fact
about the container admits every row (an admin of a team may read each
member), the per-row decisions repeat it. Deciding it once needs the
implication, that the container's condition admits each row reached, to be
checked and not only declared (see DECISIONS.md, "a guard decides per
row").

Decided by: a nested read whose per-row decisions cost at real size, with
both forms measured.

### Changes, unproven

`change` had no caller in the application the library came from, and
two of its three consumers have no store. It is ported as it was, in a
namespace of its own. Value shapes sharpen what it leaves out: an
append to a ledger is a write of a whole value shape, which is neither
an insert of an entity nor an update, and `change` refuses a value
shape.

Decided by: the first command that uses a change, and the first project
that appends value shapes through a declared write. See also "Changes
that cannot skip coercion".

### Deferred features

| feature | comes in when |
|---|---|
| multi-hop paths in a read's criteria (rules have them, as `:some`) | three real criteria need one |
| counts and row locks (`:for :update`) | a use needs one |
| default row filters (soft delete) | the first soft-deleted entity is bound |
| union relations (one entity stored across several tables of the same shape) | the first such entity is bound |
| graph queries, joins in results, generated writes | never: declined |
