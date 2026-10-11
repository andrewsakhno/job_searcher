package com.jobsearcher.android.network;

import com.jobsearcher.android.network.model.ExchangeRequest;
import com.jobsearcher.android.network.model.ExchangeResponse;
import com.jobsearcher.android.network.model.FacebookPostDto;
import com.jobsearcher.android.network.model.FacebookPostsSyncRequest;
import com.jobsearcher.android.network.model.SyncRequest;
import com.jobsearcher.android.network.model.SyncResponse;
import com.jobsearcher.android.network.model.VacancyDto;

import java.util.List;
import java.util.Map;

import okhttp3.MultipartBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Query;

/**
 * All calls go to the webapp's sync port (8765), which serves the full REST API — reachable via
 * LAN discovery or the Tailscale fallback host, so the direct CV/score calls below work even when
 * the phone and the webapp are on different networks.
 */
public interface SyncApiService {

    @GET("api/sync/ping")
    Call<Map<String, String>> ping();

    @POST("api/sync")
    Call<SyncResponse> sync(@Body SyncRequest request);

    /** Outbox/inbox transport for vacancies and Facebook posts — see {@code SyncManager#exchange}. */
    @POST("api/sync/exchange")
    Call<ExchangeResponse> exchange(@Body ExchangeRequest request);

    /** FB Groups tab's pull-to-refresh — pushes swiped-away/hidden/useful post ids and pulls a fresh
     *  FB-posts-only snapshot, skipping the full {@link #sync} round-trip so it never touches
     *  vacancies/notes/etc. Also triggers the webapp's relevance recalculation for those posts. */
    @POST("api/sync/facebook-posts")
    Call<List<FacebookPostDto>> syncFacebookPosts(@Body FacebookPostsSyncRequest request);

    /** Stored generated-CV meta for a vacancy — 404 means not generated yet. */
    @GET("api/cv-generate")
    Call<Map<String, Object>> getGeneratedCv(@Query("jobId") String jobId);

    /** Enqueues tailored-CV generation on the webapp (body: jobId + language) → 202 {id}. */
    @POST("api/cv-generate")
    Call<Map<String, Object>> requestCvGenerate(@Body Map<String, String> body);

    /** Fire-and-forget CV-match scoring request; the score arrives with a later sync. */
    @POST("api/jobs/cv-match")
    Call<Map<String, Object>> requestCvMatch(@Query("jobId") String jobId);

    /** Fire-and-forget vector-match scoring request (structural sibling of {@link #requestCvMatch});
     *  the webapp computes it synchronously but the app still just waits for the score with a later
     *  sync, mirroring the CV-match pill's behavior instead of reading this call's response body. */
    @POST("api/jobs/cv-match-vector")
    Call<Map<String, Object>> requestVectorMatch(@Query("jobId") String jobId);

    /** Current webapp state of a single vacancy — backs the long-press "Reload" action. 404 if the jobId doesn't exist. */
    @GET("api/sync/job/{jobId}")
    Call<VacancyDto> getVacancy(@Path("jobId") String jobId);

    /** Raw tailored-CV PDF bytes for a vacancy — top-level path (not under /api/); fetched via the
     *  app's own Retrofit client so the app's cleartext-HTTP permission applies, then cached locally. */
    @GET("cv-generate/pdf")
    Call<okhttp3.ResponseBody> getGeneratedCvPdf(@Query("jobId") String jobId);

    /** Settings' "Share log" action — uploads a captured logcat file for later browser download at {@code GET /device-log}. */
    @Multipart
    @POST("api/sync/log")
    Call<Void> uploadLog(@Part MultipartBody.Part file);

    /** Registers/refreshes this device's FCM token — see {@code FcmService#onNewToken} and {@code SyncManager#registerFcmTokenIfNeeded}. */
    @POST("api/sync/push-token")
    Call<Void> registerPushToken(@Body Map<String, String> body);

    /** The Notification tab's "Send" action on a {@code LinkedinReadyDraft} — {@code text} is the candidate's edit, if any. The extension's own poll picks up the approval and actually clicks Send in the browser. */
    @PATCH("api/extension/linkedin-chat/ready-drafts/{id}/approve-send")
    Call<Map<String, Object>> approveLinkedinDraftSend(@Path("id") long id, @Body Map<String, String> body);

    /** The Notification tab's "Answer" action on a {@code needsAnswer} row — {@code {answer: "..."}}. Backend re-drafts server-side and resolves this same row into a normal ready-to-send draft; nothing to read back from this response, the result arrives via the next sync/push. */
    @PATCH("api/extension/linkedin-chat/ready-drafts/{id}/answer")
    Call<Map<String, Object>> answerLinkedinPendingQuestion(@Path("id") long id, @Body Map<String, String> body);

    /** The Notification tab's "Cancel" action on an actionable row — {@code {cancelled: true}} — same endpoint the webapp's Recent-activity chat view toggles. The extension excludes a cancelled draft from every send path, whatever {@code approvedForSend} says. */
    @PATCH("api/extension/linkedin-chat/ready-drafts/{id}/cancel")
    Call<Map<String, Object>> cancelLinkedinDraft(@Path("id") long id, @Body Map<String, Boolean> body);
}
