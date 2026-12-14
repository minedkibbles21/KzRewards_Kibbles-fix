package com.kzrewards.storage;

import com.kzrewards.model.RewardsData;

public interface RewardsStorageBackend {

    void init() throws Exception;

    RewardsData load() throws Exception;

    void save(RewardsData rewardsData) throws Exception;

    void close();
}
