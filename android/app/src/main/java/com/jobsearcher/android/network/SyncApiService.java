package com.jobsearcher.android.network;

import com.jobsearcher.android.network.model.SyncRequest;
import com.jobsearcher.android.network.model.SyncResponse;

import java.util.Map;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.POST;

public interface SyncApiService {

    @GET("api/sync/ping")
    Call<Map<String, String>> ping();

    @POST("api/sync")
    Call<SyncResponse> sync(@Body SyncRequest request);
}
