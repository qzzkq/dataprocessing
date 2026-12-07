(ns clojure-tasks.task-c4)

(def ^:private production-line
  [{:inputs {:iron-ore 5} :outputs [:metal] :quantity 5}
   {:inputs {:metal 5} :outputs [:gear-metal :safe-metal] :quantity 5}
   {:inputs {:gear-metal 5} :outputs [:gears] :quantity 10}
   {:inputs {:lumber 5 :gears 10} :outputs [:clocks] :quantity 1}
   {:inputs {:safe-metal 5} :outputs [:safes] :quantity 1}])

(defn- reserve! [stock inputs]
  (let [[before after]
        (swap-vals! stock
                    (fn [inventory]
                      (if (every? (fn [[resource quantity]]
                                    (>= (get inventory resource) quantity))
                                  inputs)
                        (reduce-kv (fn [remaining resource quantity]
                                     (update remaining resource - quantity))
                                   inventory inputs)
                        inventory)))]
    (not (identical? before after))))

(declare produce)

(defn- receive-stock [{:keys [stock resource processors] :as storage} quantity]
  (swap! stock update resource + quantity)
  (doseq [processor processors]
    (send processor produce))
  storage)

(defn- produce [{:keys [stock inputs outputs quantity batches] :as processor}]
  (loop [batches batches]
    (if (reserve! stock inputs)
      (do
        (send (nth outputs (mod batches (count outputs))) receive-stock quantity)
        (recur (inc batches)))
      (assoc processor :batches batches))))

(defn simulate [ore lumber]
  (when-not (every? nat-int? [ore lumber])
    (throw (IllegalArgumentException. "Stock must contain non-negative integers")))
  (let [resources (into [:iron-ore :lumber] (mapcat :outputs production-line))
        stock (atom (zipmap resources (repeat 0)))
        storages (into {} (map (fn [resource]
                                 [resource (agent {:stock stock :resource resource})])
                               resources))
        processors (mapv (fn [{:keys [inputs outputs quantity]}]
                           (agent {:stock stock
                                   :inputs inputs
                                   :outputs (mapv storages outputs)
                                   :quantity quantity
                                   :batches 0}))
                         production-line)]
    (doseq [[resource storage] storages]
      (send storage assoc :processors
            (filterv #(contains? (:inputs @%) resource) processors)))
    (send (storages :iron-ore) receive-stock ore)
    (send (storages :lumber) receive-stock lumber)
    (await (storages :iron-ore) (storages :lumber))
    (doseq [[recipe processor] (map vector production-line processors)]
      (await processor)
      (apply await (map storages (:outputs recipe))))
    (let [inventory @stock]
      {:produced (select-keys inventory [:clocks :safes])
       :stock inventory})))

(defn -main [& args]
  (try
    (if (seq args)
      (let [[ore lumber] (map parse-long args)]
        (prn (simulate ore lumber)))
      (doseq [[scenario ore] [[:normal 100] [:shortage 30]]]
        (prn (assoc (simulate ore 50) :scenario scenario))))
    (finally (shutdown-agents))))
