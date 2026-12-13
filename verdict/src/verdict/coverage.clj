(ns verdict.coverage
  "What a run reached, said in the declarations' terms: each operation
   admitted and refused, and for what reason; each `requires` found true and
   false; each invariant checked; each value of every enumerated attribute
   seen in a world. A run that never refuses an operation never tested its
   refusal, and `missing` says so."
  (:require
   [lexicon.core :as lexicon]
   [malli.core :as m]))

(def empty-coverage
  {:operations {} :invariants {} :values {}})

(defn- reason [refusal]
  (if (map? refusal) (or (:reason refusal) :refused) refusal))

(defn step
  "Coverage `cov` with one step of operation `op` counted."
  [cov op {:keys [admitted? refusal requires?]}]
  (-> cov
      (update-in [:operations op (if admitted? :admitted :refused)] (fnil inc 0))
      (update-in [:operations op (if requires? :requires-true :requires-false)] (fnil inc 0))
      (cond-> (not admitted?)
        (update-in [:operations op :reasons (reason refusal)] (fnil inc 0)))))

(defn- seen-entities
  "Every entity `vocab` sees, name -> description: its own and those of the
   vocabularies it uses, transitively."
  [vocab]
  (into (or (lexicon/entities vocab) {}) (mapcat seen-entities) (lexicon/uses vocab)))

(defn- enums
  "Every enumerated attribute of the entities `vocab` sees: `{k #{values}}`."
  [vocab]
  (into {}
        (for [[_ {:keys [attrs]}] (seen-entities vocab)
              [k {:keys [schema]}] attrs
              :let [s (m/schema schema)
                    s (if (= :maybe (m/type s)) (first (m/children s)) s)]
              :when (= :enum (m/type s))]
          [k (set (m/children s))])))

(defn world
  "Coverage `cov` with what world `w` holds of enumerated attributes, and the
   invariants `invs` checked of it, counted."
  [cov vocab invs w]
  (let [es (enums vocab)]
    (-> cov
        (update :values (fn [seen]
                          (reduce (fn [seen [k _]]
                                    (let [e (keyword (namespace k))]
                                      (reduce (fn [seen v] (cond-> seen (some? (get v k)) (update k (fnil conj #{}) (get v k))))
                                              seen (vals (get w e)))))
                                  seen es)))
        (update :invariants (fn [m]
                              (reduce (fn [m {:invariant/keys [name on]}]
                                        (update m name (fnil + 0) (count (get w on))))
                                      m invs))))))

(defn merge-coverage
  "Two coverages as one."
  [a b]
  {:operations (merge-with (fn [x y] (merge-with #(if (map? %1) (merge-with + %1 %2) (+ %1 %2)) x y))
                           (:operations a) (:operations b))
   :invariants (merge-with + (:invariants a) (:invariants b))
   :values (merge-with into (:values a) (:values b))})

(defn missing
  "What coverage `cov` of operations `ops` and invariants `invs` over `vocab`
   never reached, as data: operations never admitted, and never refused
   where their `requires` could refuse them; invariants never checked against
   an entity; enumerated values never seen."
  [cov vocab ops invs]
  (let [os (:operations cov)]
    {:never-admitted (vec (for [o ops :let [n (:operation/name o)] :when (zero? (get-in os [n :admitted] 0))] n))
     ;; an operation whose `requires` is true can never be refused
     :never-refused (vec (for [o ops :let [n (:operation/name o)]
                               :when (and (not (true? (:operation/requires o true)))
                                          (zero? (get-in os [n :refused] 0)))]
                           n))
     :invariants-never-checked (vec (for [i invs :let [n (:invariant/name i)]
                                          :when (zero? (get-in cov [:invariants n] 0))]
                                      n))
     :values-never-seen (into {} (for [[k vs] (enums vocab)
                                       :let [unseen (remove (get-in cov [:values k] #{}) vs)]
                                       :when (seq unseen)]
                                   [k (set unseen)]))}))
