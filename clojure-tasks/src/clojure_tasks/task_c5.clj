(ns clojure-tasks.task-c5
  (:import [java.util.concurrent CyclicBarrier TimeUnit]))

(defn- transact [metrics action]
  (let [result (dosync
                (vswap! metrics update :transaction-attempts inc)
                (action))]
    (vswap! metrics update :transactions inc)
    result))

(defn- take-forks! [metrics id forks]
  (transact metrics
            (fn []
              (when (every? #(nil? (:owner @%)) forks)
                (doseq [fork forks]
                  (alter fork assoc :owner id))
                true))))

(defn- return-forks! [metrics forks ate?]
  (transact metrics
            (fn []
              (doseq [fork forks]
                (alter fork (fn [state]
                              (cond-> (assoc state :owner nil)
                                ate? (update :uses inc))))))))

(defn- dine! [metrics id forks dine-ms]
  (loop []
    (if (take-forks! metrics id forks)
      (let [ate? (volatile! false)]
        (try
          (Thread/sleep dine-ms)
          (vreset! ate? true)
          (vswap! metrics update :meals inc)
          (finally (return-forks! metrics forks @ate?))))
      (do
        (vswap! metrics update :blocked-acquisitions inc)
        (Thread/sleep 1)
        (recur)))))

(defn- meet! [^CyclicBarrier barrier]
  (.await barrier 10 TimeUnit/SECONDS))

(defn- livelock-round! [metrics id [left right] barrier]
  (take-forks! metrics id [left])
  (try
    (meet! barrier)
    (when-not (take-forks! metrics id [right])
      (vswap! metrics update :blocked-acquisitions inc))
    (meet! barrier)
    (finally (return-forks! metrics [left] false))))

(defn simulate [{:keys [philosophers rounds think-ms dine-ms mode]
                 :or {philosophers 5 rounds 20 think-ms 1 dine-ms 2 mode :atomic}}]
  (when-not (and (pos-int? philosophers) (>= philosophers 2)
                 (every? nat-int? [rounds think-ms dine-ms])
                 (#{:atomic :livelock} mode))
    (throw (IllegalArgumentException. "Invalid philosopher simulation settings")))
  (let [forks (mapv (fn [_] (ref {:owner nil :uses 0})) (range philosophers))
        start (promise)
        barrier (when (= mode :livelock) (CyclicBarrier. philosophers))
        started (System/nanoTime)
        workers (mapv (fn [id]
                        (future
                          (let [pair [(forks id) (forks (mod (inc id) philosophers))]
                                metrics (volatile! {:transaction-attempts 0
                                                    :transactions 0
                                                    :blocked-acquisitions 0
                                                    :meals 0})]
                            @start
                            (dotimes [_ rounds]
                              (Thread/sleep think-ms)
                              (if barrier
                                (livelock-round! metrics id pair barrier)
                                (dine! metrics id pair dine-ms)))
                            @metrics)))
                      (range philosophers))]
    (deliver start true)
    (let [results (mapv deref workers)
          {:keys [transaction-attempts transactions] :as totals}
          (reduce #(merge-with + %1 (dissoc %2 :meals)) {} results)]
      (assoc totals
             :mode mode
             :philosophers philosophers
             :meals (mapv :meals results)
             :fork-uses (mapv #(:uses @%) forks)
             :stm-restarts (- transaction-attempts transactions)
             :elapsed-ms (/ (- (System/nanoTime) started) 1e6)))))

(defn -main [& args]
  (try
    (if (seq args)
      (let [[philosophers rounds think-ms dine-ms mode] args]
        (prn (simulate {:philosophers (parse-long philosophers)
                        :rounds (if rounds (parse-long rounds) 20)
                        :think-ms (if think-ms (parse-long think-ms) 1)
                        :dine-ms (if dine-ms (parse-long dine-ms) 2)
                        :mode (if mode (keyword mode) :atomic)})))
      (doseq [philosophers [4 5]
              mode [:atomic :livelock]]
        (prn (simulate {:philosophers philosophers :mode mode}))))
    (finally (shutdown-agents))))
