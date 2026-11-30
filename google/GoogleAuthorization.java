package local.snotes.companion;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.content.Intent;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

final class GoogleAuthorization {
    private static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    static final int CHOOSE = 301, CONSENT = 302;
    private final Activity activity;
    private String requestedAccount;
    private String cachedToken, cachedAccount;
    private long expires;

    interface Result { void accept(String account, String token, Exception error); }

    GoogleAuthorization(Activity activity) { this.activity = activity; }

    void choose() {
        Intent intent = AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"},
                null, null, null, null);
        activity.startActivityForResult(intent, CHOOSE);
    }

    void handle(int request, int result, Intent data, Result callback) {
        if (result != Activity.RESULT_OK || data == null) {
            callback.accept(null, null, new IOException("Google Drive connection cancelled"));
            return;
        }
        if (request == CHOOSE) {
            requestedAccount = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
            if (requestedAccount == null) {
                callback.accept(null, null, new IOException("No Google account selected"));
                return;
            }
            Identity.getAuthorizationClient(activity).authorize(request(requestedAccount))
                    .addOnSuccessListener(activity, authorization -> {
                        try {
                            if (authorization.hasResolution()) {
                                activity.startIntentSenderForResult(authorization.getPendingIntent().getIntentSender(),
                                        CONSENT, null, 0, 0, 0);
                            } else {
                                callback.accept(requestedAccount, token(authorization), null);
                            }
                        } catch (Exception ex) { callback.accept(null, null, ex); }
                    }).addOnFailureListener(activity, ex -> callback.accept(null, null, ex));
        } else {
            try {
                AuthorizationResult authorization = Identity.getAuthorizationClient(activity)
                        .getAuthorizationResultFromIntent(data);
                callback.accept(requestedAccount, token(authorization), null);
            } catch (Exception ex) { callback.accept(null, null, ex); }
        }
    }

    String pendingAccount() { return requestedAccount; }

    void restoreAccount(String account) { requestedAccount = account; }

    synchronized String accessToken(String email) throws Exception {
        if (email.equals(cachedAccount) && expires > android.os.SystemClock.elapsedRealtime()) return cachedToken;
        AuthorizationResult authorization = Tasks.await(Identity.getAuthorizationClient(activity)
                .authorize(request(email)), 20, TimeUnit.SECONDS);
        if (authorization.hasResolution()) throw new IOException("Reconnect Google Drive from Account to resume sync");
        remember(email, token(authorization));
        return cachedToken;
    }

    synchronized void remember(String account, String token) {
        cachedAccount = account;
        cachedToken = token;
        expires = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(40);
    }

    private static AuthorizationRequest request(String email) {
        return AuthorizationRequest.builder().setAccount(new Account(email, "com.google"))
                .setRequestedScopes(Collections.singletonList(new Scope(SCOPE))).build();
    }

    private static String token(AuthorizationResult authorization) throws IOException {
        String value = authorization.getAccessToken();
        if (value == null || value.isEmpty()) throw new IOException("Google Drive permission was not granted");
        return value;
    }
}
