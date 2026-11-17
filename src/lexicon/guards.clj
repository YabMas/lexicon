(ns lexicon.guards
  "Who may read or change what, as conditions (`lexicon.conditions`) placed
   where a view reaches what they guard. Guards are data, one per guarded
   entity:

     {e {:criteria c}}       who may, `c` a condition or {action c}
     {e {:contained true}}   `e` is its container's: whoever may do a thing
                             to the container may do it to the `e`s in it

   A condition names whoever it decides for by parameter (`[:param p]`);
   `fold` evaluates what depends on them alone, so the guards a reader is
   decided under are data a caller can key a compiled read by.

   Guards may be stated in parts, each where its entity or its arm is
   known, and joined (`union`): an entity several parts guard is guarded
   by any of their arms.

   An entity the guards do not name is not guarded, and nothing reads it
   for a reader: being contained in a guarded entity guards nothing until
   the guards say so. A contained entity is decided by the guard of the
   container its `:lexicon/parent` reference names, or that container's
   when it is contained too (`guard-of`). A read of a view decides a guard
   at every position where the view enters an entity, but for a step along
   the containment under one guard, already decided (`plan`). A list
   of what a reader may see is the same rule as its criteria (`admits`).
   A write is decided on the instances it changes and the containers it
   puts something in (`positions`), each a read of that instance."
  (:require
   [lexicon.core :as lexicon]
   [lexicon.conditions :as conditions]
   [malli.core :as m]))

(defn- fail
  [msg data]
  (throw (ex-info msg data)))

(defn- per-action
  "`x`, a condition or action -> condition, with `f` applied to each."
  [x f]
  (if (map? x) (update-vals x f) (f x)))

(defn fold
  "`guards` with every condition folded by `values` (see
   `lexicon.conditions/fold`): the guards one reader is decided under."
  [guards values]
  (let [f #(conditions/fold % values)]
    (update-vals guards
                 (fn [g]
                   (cond-> g
                     (:criteria g) (update :criteria per-action f))))))

(defn union
  "The guards of every one of `parts` (each as this namespace takes
   guards) as one: an entity several of them name admits whoever any of
   their criteria admit, action by action. Parts naming one entity state
   its criteria alike, each a condition or each per action; a part saying
   nothing of an action another names gives that action no arm. An entity
   one part states as contained no other part gives criteria."
  [& parts]
  (letfn [(criteria [e a b]
            (cond
              (nil? a) b
              (nil? b) a
              (and (map? a) (map? b)) (merge-with (fn [x y] [:or x y]) a b)
              (or (map? a) (map? b)) (fail (str "the guards of " e " state their criteria unlike: one per action, one for every action")
                                           {:entity e})
              :else [:or a b]))
          (join [e a b]
            (cond
              (and (:contained a) (:contained b)) a
              (or (:contained a) (:contained b)) (fail (str "the guards of " e " state it both as contained and by criteria")
                                                       {:entity e})
              :else {:criteria (criteria e (:criteria a) (:criteria b))}))]
    (reduce (fn [guards part]
              (reduce-kv (fn [guards e g]
                           (assoc guards e (if (contains? guards e) (join e (guards e) g) g)))
                         guards
                         part))
            {}
            parts)))

(declare guard-of)

(defn check
  "`guards` (folded for a reader, see `fold`), when they are sound over
   `vocab` for the closed set `actions`; throws naming the first fault.
   Sound: every entity named is the vocabulary's; each guard is criteria or
   `{:contained true}` and nothing else; a contained entity is decided by a
   guard with criteria up its parent references; criteria given per action
   name some of `actions` and nothing else, an entity having the actions
   its guard states; and every condition is one the vocabulary
   allows of that entity (`lexicon.conditions/normalize`). What a caller
   runs when its guards are defined, so a rule naming an attribute or an
   action that does not exist fails there and not at the first read under
   it."
  [vocab guards actions]
  (let [actions (set actions)]
    (doseq [[e {:keys [criteria contained] :as g}] guards]
      (lexicon/entity-named vocab e)
      (cond
        (seq (dissoc g :criteria :contained))
        (fail (str "the guard of " e " says more than criteria or contained") {:entity e :keys (keys g)})

        (and contained (some? criteria))
        (fail (str "the guard of " e " states it both as contained and by criteria") {:entity e})

        contained
        (when-not (guard-of vocab guards e)
          (fail (str e " is stated as contained in an entity no guard gives criteria") {:entity e}))

        (nil? criteria)
        (fail (str "the guard of " e " has no criteria") {:entity e})

        (map? criteria)
        (do (when (or (empty? criteria) (not (every? actions (keys criteria))))
              (fail (str "the guard of " e " states criteria for " (vec (sort (keys criteria)))
                         ", which are not among the actions " (vec (sort actions)))
                    {:entity e :stated (set (keys criteria)) :actions actions}))
            (doseq [c (vals criteria)] (conditions/normalize vocab e c)))

        :else (conditions/normalize vocab e criteria)))
    guards))

(defn- for-action
  [x action entity]
  (if (map? x)
    (if (contains? x action)
      (get x action)
      (fail (str "the guard of " entity " says nothing of " action) {:entity entity :action action}))
    x))

(defn- parent-reference
  "The parent reference of entity `e`, or nil for a root."
  [vocab e]
  (let [{:keys [attrs order]} (lexicon/entity-named vocab e)]
    (some #(when (:parent? (attrs %)) (attrs %)) order)))

(defn guard-of
  "`[g hops]` for entity `e` under `guards`: `g` the entity whose criteria
   decide `e`, itself or the container it is stated as contained in, and
   `hops` the parent references walked from `e` to it (`[]` when `e` has
   criteria of its own). nil when `guards` do not name `e`, or state it as
   contained in something they do not name. Throws for an entity stated as
   contained that has no parent reference."
  [vocab guards e]
  (loop [e e hops []]
    (let [g (get guards e)]
      (cond
        (nil? g) nil
        (not (:contained g)) [e hops]
        (> (count hops) (count (lexicon/entities vocab))) (fail (str "the parents of " e " form a cycle") {:entity e})
        :else (let [p (or (parent-reference vocab e)
                          (fail (str e " is stated as contained and has no parent reference") {:entity e}))]
                (recur (:to p) (conj hops (:key p))))))))

(defn- guard-of!
  [vocab guards e]
  (or (guard-of vocab guards e)
      (fail (str e " is not guarded: the guards neither give it criteria nor state it as contained") {:entity e})))

(defn- rule-of
  "The normalized condition of guard `g` for `action`."
  [vocab guards g action]
  (let [guard (guards g)]
    (when-not (contains? guard :criteria)
      (fail (str "the guard of " g " has no criteria") {:entity g}))
    (conditions/normalize vocab g (for-action (:criteria guard) action g))))

(defn admits
  "The condition, over entity `e`, admitting the instances a reader may
   `action` under `guards`: its guard's rule, lifted along the containment
   when `e` is guarded by a container. What a list of `e` for that reader
   selects by."
  [vocab guards action e]
  (let [[g hops] (guard-of! vocab guards e)]
    (conditions/lift hops (rule-of vocab guards g action))))

(defn positions
  "Where a write is decided, as `[[entity id] ..]`: the instances a reader
   must be admitted to, each by the guard of that entity (`guard-of`), for
   the write to be theirs to make. `write` is exactly one of

     {:create e :parent id}        a new `e` in the container with `id`
     {:change e :id id}            an `e` updated or removed
     {:move e :id id :parent id'}  an `e` put in another container

   Nothing yet exists to decide a creation on, so its container decides
   it; a move takes something out of one container's guard and puts it
   under another's, so both decide. Throws for a write of any other shape,
   for an entity `guards` do not guard (what no rule covers is nobody's to
   write), and for creating or moving an entity with no parent reference:
   no guard reaches what nothing contains yet, and whether a reader may
   create one is the caller's own rule."
  [vocab guards write]
  (let [shapes {:create #{:create :parent} :change #{:change :id} :move #{:move :id :parent}}
        kind (first (filter #(contains? write %) [:create :change :move]))
        e (get write kind)
        container (fn [e]
                    (or (:to (parent-reference vocab e))
                        (fail (str e " has no parent reference; no guard decides where it is created")
                              {:entity e :write write})))]
    (when-not (and kind (= (shapes kind) (set (keys write))) (every? some? (vals write)))
      (fail (str "not a write: " (pr-str write)) {:write write}))
    (when-not (guard-of vocab guards e)
      (fail (str e " is not guarded; no rule decides a write of it") {:entity e :write write}))
    (case kind
      :create [[(container e) (:parent write)]]
      :change [[e (:id write)]]
      :move [[e (:id write)] [(container e) (:parent write)]])))

(defn- edge
  "How a step through attribute `k` leaves entity `e`: `:up` its parent
   reference, `:down` a relation joined on the child's parent reference,
   `:across` any other."
  [vocab e k]
  (let [a (lexicon/attribute-of vocab k)]
    (case (:kind a)
      :reference (if (:parent? a) :up :across)
      :relation (if (:parent? (lexicon/attribute-of vocab (:join a))) :down :across)
      (fail (str k " is not a reference or a relation of " e) {:entity e :key k}))))

(defn- entries
  "View `v`'s entries as `[item props schema]`."
  [v]
  (map vector (lexicon/items-of v) (map second (m/children v)) (map last (m/children v))))

(defn- inner-view
  "The view inside a view entry's schema: itself, or under `:maybe` or `:vector`."
  [s]
  (if (lexicon/view? s) s (recur (last (m/children s)))))

(defn- implied?
  "Whether deciding `site` would repeat a decision already made: it was
   entered along the containment, up a parent reference or down a relation
   joined on one, between two positions whose deciding instance is the
   same one: the contained end reaches its guard through the very
   reference stepped along (`:ref`), so the guard's rule is decided of one
   instance for both. Sharing a guard is not enough: an entity with
   criteria of its own that contains itself is another instance at each
   step, and is decided at each. A position entered any other way is never
   implied."
  [{:keys [edge guard from ref hops from-hops]}]
  (boolean (and (= guard from)
                (case edge
                  :up (= ref (first from-hops))
                  :down (= ref (first hops))
                  false))))

(defn- decision-key
  "The key the decision of `action` is read under on a node: about the
   node's own entity, or about the entity its reference `via` reaches. One
   key per action and reference, the action's namespace part of it. The
   namespace `lexicon.decides` is the planner's: a view names no key in it."
  [via action]
  (keyword "lexicon.decides"
           (str (when via (str (namespace via) "--" (name via) "--"))
                (when-let [n (namespace action)] (str n "--"))
                (name action))))

(defn- site
  "The position where a view enters entity `e` at value path `at`: its
   guard and the parent references to it (`:hops`), how it was entered
   (`:edge`, nil at the root, `:from` and `:from-hops`, the guard and hops
   of the position it was entered from, and `:ref`, the reference stepped
   along: the one followed, or the one a relation joins on), and
   `:criteria`, action ->
   the condition over `e` its guard decides there: the plan's actions, and
   at the root its `of-root` actions too. `via` is the reference
   a path is read through, the decision then read on the row holding it."
  [{:keys [vocab guards actions of-root]} e at {:keys [edge from from-hops ref via]}]
  (let [[g hops] (guard-of! vocab guards e)
        actions (if (and (empty? at) (nil? via)) (into actions of-root) actions)]
    (cond-> {:node at :entity e :guard g :hops hops :edge edge :from from :from-hops from-hops :ref ref
             :criteria (into {} (for [a actions] [a (conditions/lift hops (rule-of vocab guards g a))]))}
      via (assoc :via via))))

(defn- decisions
  "`[elements check]` for `site` where `criteria` (action -> condition) are
   decided: a view element per action, and the check reading them, nil
   when the site decides nothing."
  [{:keys [decides?]} {:keys [via] :as site} criteria]
  (if (decides? site)
    [(mapv (fn [[a c]] (list (decision-key via a) {:holds c})) criteria)
     (-> (dissoc site :criteria :hops :from-hops :ref)
         (assoc :decides (into {} (map (fn [[a _]] [a (decision-key via a)])) criteria)
                :rules criteria))]
    [[] nil]))

(declare enter)

(defn- descend
  "The selection elements and checks for one entry `[item props s]` of a
   view of entity `e`, read at value path `at`, `here` the site of `e`."
  [ctx e here at [{:keys [key kind via params criteria] :as item} props s]]
  (let [{:keys [vocab]} ctx
        step (fn [k]
               (let [a (lexicon/attribute-of vocab k)]
                 {:edge (edge vocab e k) :from (:guard here) :from-hops (:hops here)
                  :ref (if (= :relation (:kind a)) (:join a) k)}))
        el (fn [k] (if (:optional props) [k {:optional true}] k))]
    (case kind
      :own {:selection [(el key)] :checks []}

      :holds (if (= "lexicon.decides" (namespace key))
               (fail (str key " is a key of the planner's; a view's decision is read under another")
                     {:key key})
               {:selection [(list key {:holds criteria})] :checks []})

      ;; Read through a reference without nesting it: decided on `e`'s row,
      ;; across the reference, and not at all where the reference is nil.
      :path
      (let [st (site ctx (keyword (namespace key)) at (assoc (step via) :via via))
            nullable? (:nullable? (lexicon/attribute-of vocab via))
            across (update-vals (:criteria st)
                                (fn [c] (if nullable? [:or [:= via nil] [:some via c]] [:some via c])))
            [els check] (decisions ctx st across)]
        {:selection (into [(el key)] els) :checks (if check [check] [])})

      :one
      (let [entered (enter ctx (:to (lexicon/attribute-of vocab key)) (entries (inner-view s)) (conj at key) (step key))]
        {:selection [{key (:selection entered)}] :checks (:checks entered)})

      :many
      (let [child (keyword (namespace (:join item)))
            entered (enter ctx child (entries (inner-view s)) (conj at key :*) (step key))]
        {:selection [{(if (seq params) (list key params) key) (:selection entered)}]
         :checks (:checks entered)}))))

(defn- enter
  "Entering entity `e` to read entries `es` at value path `at`, entered as
   `how` (`{:edge :from}`, nil at the root): the selection and the checks."
  [ctx e es at how]
  (let [st (site ctx e at how)
        [els check] (decisions ctx st (:criteria st))
        children (mapv #(descend ctx e st at %) es)]
    {:selection (vec (distinct (concat (mapcat :selection children) els)))
     :checks (vec (distinct (into (if check [check] []) (mapcat :checks) children)))}))

(defn plan
  "The read of view `v` for one reader who means to do each of `actions` (a
   collection, or one action) to what it selects, under `guards` (folded for
   that reader, see `fold`), as data:

     :view     the view a store reads: `v`, with a decision (`'(k {:holds
               c})`, see `lexicon/view`) wherever a guard decides, one per
               action; the same for every reader the guards are the same
               data for
     :checks   where each decision is read: `{:node :entity :guard :edge
               :from :decides :rules}`, `:node` the value path to the entity
               holding them (`:*` each element of a vector), `:decides`
               action -> key, `:rules` action -> the condition decided,
               `:via` where the decision is about the
               entity a reference of the node's reaches, and `:edge` and
               `:from` how the position was entered

   Every position where the view enters an entity is a decision of that
   entity's guard: the root, each nested reference and relation, and each
   attribute read through a reference. The plan leaves out the ones that
   would repeat a decision already made, a step along the containment
   under one guard (`implied?`), and decides the rest. `opts` `{:decide
   :every}` leaves none out: the same answers, each position decided on
   its own, which is what the pruned plan is held to. Every entity the
   view reaches is guarded, or this throws.

   `opts` `{:of-root as}` names actions decided of the root alone: what
   else the reader may do to the instance the view selects, whatever the
   entities it reaches say of them. They are among the plan's `:actions`,
   and only the root's guard has to state them."
  ([vocab guards actions v] (plan vocab guards actions v {}))
  ([vocab guards actions v {:keys [decide of-root]}]
   (let [actions (if (keyword? actions) [actions] (vec (distinct actions)))
         _ (when (empty? actions)
             (fail "a plan decides at least one action" {}))
         of-root (vec (sort (remove (set actions) (set of-root))))
         root (lexicon/root-of v)
         {:keys [selection checks]} (enter {:vocab vocab :guards guards :actions actions :of-root of-root
                                            :decides? (if (= :every decide) (constantly true) (complement implied?))}
                                           root (entries v) [] nil)]
     {:view (lexicon/view vocab selection root)
      :actions (into actions of-root)
      :checks checks})))

(defn- at-path
  "Every `[concrete-path node]` `path` names in `value`, `:*` standing for
   each element of a vector; a nil along the way names nothing."
  [value path]
  (reduce (fn [pvs k]
            (mapcat (fn [[p v]]
                      (cond
                        (nil? v) []
                        (= :* k) (map-indexed (fn [i x] [(conj p i) x]) v)
                        :else [[(conj p k) (get v k)]]))
                    pvs))
          [[[] value]]
          path))

(defn refusals
  "Action -> nil for each action of `plan` every guard admits the reader to
   in `value`, a value of its view; else `{:entity :guard :action :path
   :rule}`, the first position refused: `:path` the value path to it and
   never an id, and `:rule` the condition that did not hold there, as it
   was decided for this kind of reader. The rule names the reader only by
   parameter and holds no fact about the instance, so a refusal says what
   was required and nothing of who asked or what was asked for. A decision
   the value lacks is a refusal."
  [plan value]
  (into {}
        (for [a (:actions plan)]
          [a (first (for [{:keys [node via entity guard decides rules]} (:checks plan)
                          :let [k (decides a)]
                          :when k
                          [p n] (at-path value node)
                          :when (and (some? n) (not (true? (get n k))))]
                      {:entity entity :guard guard :action a :path (cond-> p via (conj via))
                       :rule (get rules a)}))])))

(defn- update-at
  "`value` with `f` applied to every node `path` names in it (as
   `at-path`), a nil along the way left as it is."
  [value path f]
  (cond
    (nil? value) value
    (empty? path) (f value)
    (= :* (first path)) (mapv #(update-at % (rest path) f) value)
    (contains? value (first path)) (update value (first path) #(update-at % (rest path) f))
    :else value))

(defn shown
  "`value`, a value of `plan`'s view, as a value of the view it was planned
   for: its decisions left out, and nothing else walked."
  [plan value]
  (reduce (fn [v {:keys [node decides]}]
            (update-at v node #(apply dissoc % (vals decides))))
          value
          (:checks plan)))

(defn outcome
  "What a read of `plan`'s view gave a reader who means to do `action` (one
   of the plan's actions): `{:status :missing}` for no `value`; `{:status
   :refused :refusal r}` where a guard refuses `action` (see `refusals`);
   else `{:status :found :value :may}`, the value `shown`, and `:may` the
   plan's actions every guard admits the reader to. A reader is refused,
   never shown less. Throws for an action the plan does not decide."
  [plan action value]
  (when-not (some #{action} (:actions plan))
    (fail (str "the plan does not decide " action) {:action action :actions (:actions plan)}))
  (if (nil? value)
    {:status :missing}
    (let [refused (refusals plan value)]
      (if-let [r (refused action)]
        {:status :refused :refusal r}
        {:status :found :value (shown plan value)
         :may (into #{} (keep (fn [[a r]] (when-not r a))) refused)}))))
