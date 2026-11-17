# Lexicon: open questions

Each says what is undecided and what would decide it. When one is settled it
moves to DECISIONS.md.

## Aggregates

`:lexicon/parent` means "contained in", not "the boundary of a consistency
unit". A chain of parents can run from the smallest entity to the largest,
and taking it as the aggregate makes the top of the chain the root of
everything. An aggregate would be one more declaration, for instance
`{:lexicon/aggregate :course}` on its members.

From that declaration a lot follows:
- table ownership, through the bindings;
- a ratchet on writes that cross aggregates;
- a context map generated from the references that cross them;
- checks on merge and erasure, from every reference to an entity.

Decided by: a domain that proposes an aggregate per entity, and the
declaration that would state it.

## Sum types at the entity level

`:lexicon/kinds` names kinds but does not give each kind its own attributes.
An entity whose kinds carry different attributes needs that: the vocabulary
declares the cases, the store says how it tells them apart (a
discriminator, or a table per kind), and a view over all of them is a Malli
`:multi`.

Decided by: the first entity whose kinds need attributes of their own.

## Changes that cannot skip coercion

`row` checks and encodes a change, but a named write can still be called with
a hand-built column map. A write that takes a change value and runs `row`
itself would make the coercion impossible to skip. Inserts also need keys an
update leaves optional.

Undecided: whether a change distinguishes insert from update, and whether
named writes take changes rather than columns.

## The vocabulary below views and conditions

A view's `:where` is a condition, but `lexicon/view` cannot normalize it:
conditions are written in the vocabulary, which is in `lexicon` with the
views. Whoever compiles a view normalizes its `:where`, so one the
vocabulary does not allow fails at compile and not where the view is
defined.

Decided by: a view with a `:where` that fails late, or a second thing
views need from conditions.

## Lists rooted below the guard

A list of what a guarded entity contains ("every team in an org this reader
may see") can lift the guard's criteria along the containment (nested
existence), or list the guarded roots first and descend from them. Each
was slower in one measured case: the lift for a reader with few roots, the
descent for a reader with many.

Decided by: the first such list at real size, with its plan measured for
both kinds of reader.

## A page of a list a rule admits millions to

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

## A rule decided once for a whole relation

A guard reached inside a relation decides once per row. Where one fact
about the container admits every row (an admin of a team may read each
member), the per-row decisions repeat it. Deciding it once needs the
implication, that the container's condition admits each row reached, to be
checked and not only declared (see DECISIONS.md, "a guard decides per
row").

Decided by: a nested read whose per-row decisions cost at real size, with
both forms measured.

## Deferred features

| feature | comes in when |
|---|---|
| multi-hop paths in a read's criteria (rules have them, as `:some`) | three real criteria need one |
| counts and row locks (`:for :update`) | a use needs one |
| default row filters (soft delete) | the first soft-deleted entity is bound |
| union relations (one entity stored across several tables of the same shape) | the first such entity is bound |
| graph queries, joins in results, generated writes | never: declined |
