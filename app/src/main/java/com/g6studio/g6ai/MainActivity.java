package com.g6studio.g6ai;

import android.app.Activity;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.ClearCredentialStateRequest;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException;
import com.google.firebase.auth.AuthCredential;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

public class MainActivity extends Activity {
    private WebView webView;
    private FirebaseAuth auth;
    private FirebaseFirestore db;
    private CredentialManager credentialManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        auth = FirebaseAuth.getInstance();
        db = FirebaseFirestore.getInstance();
        credentialManager = CredentialManager.create(getBaseContext());

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        webView.addJavascriptInterface(new AppBridge(), "G6Native");
        webView.setWebViewClient(new WebViewClient());
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onStart() {
        super.onStart();
        sendAuthState();
    }

    private void js(String script) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(script, null);
        });
    }

    private void sendAuthState() {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null) {
            js("window.onG6AuthChanged && window.onG6AuthChanged(null)");
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("uid", user.getUid());
            obj.put("name", user.getDisplayName());
            obj.put("email", user.getEmail());
            obj.put("photo", user.getPhotoUrl() == null ? "" : user.getPhotoUrl().toString());
            js("window.onG6AuthChanged && window.onG6AuthChanged(" + obj.toString() + ")");
        } catch (Exception ignored) {}
    }

    private void startGoogleSignIn() {
        int id = getResources().getIdentifier("default_web_client_id", "string", getPackageName());
        if (id == 0) {
            js("window.onG6NativeError && window.onG6NativeError('В Firebase пока нет OAuth client ID. Нужен обновлённый google-services.json')");
            return;
        }
        String serverClientId = getString(id);
        GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                .setServerClientId(serverClientId)
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(false)
                .build();
        GetCredentialRequest request = new GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build();

        credentialManager.getCredentialAsync(
                this, request, new CancellationSignal(),
                command -> runOnUiThread(command),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override
                    public void onResult(GetCredentialResponse result) {
                        handleCredential(result.getCredential());
                    }
                    @Override
                    public void onError(@NonNull GetCredentialException e) {
                        js("window.onG6NativeError && window.onG6NativeError(" + JSONObject.quote("Google-вход: " + e.getMessage()) + ")");
                    }
                }
        );
    }

    private void handleCredential(Credential credential) {
        if (!(credential instanceof CustomCredential) ||
                !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
            js("window.onG6NativeError && window.onG6NativeError('Не удалось получить Google credential')");
            return;
        }
        try {
            GoogleIdTokenCredential google = GoogleIdTokenCredential.createFrom(((CustomCredential) credential).getData());
            AuthCredential firebaseCredential = GoogleAuthProvider.getCredential(google.getIdToken(), null);
            auth.signInWithCredential(firebaseCredential).addOnCompleteListener(this, task -> {
                if (task.isSuccessful()) {
                    sendAuthState();
                    loadCloudChats();
                } else {
                    String message = task.getException() == null ? "Ошибка Firebase Auth" : task.getException().getMessage();
                    js("window.onG6NativeError && window.onG6NativeError(" + JSONObject.quote(message) + ")");
                }
            });
        } catch (GoogleIdTokenParsingException e) {
            js("window.onG6NativeError && window.onG6NativeError('Не удалось разобрать Google ID token')");
        }
    }

    private void loadCloudChats() {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null) return;
        db.collection("users").document(user.getUid()).collection("chats").get()
                .addOnSuccessListener(snapshot -> {
                    JSONArray arr = new JSONArray();
                    for (com.google.firebase.firestore.DocumentSnapshot doc : snapshot.getDocuments()) {
                        Map<String, Object> data = doc.getData();
                        if (data != null) arr.put(new JSONObject(data));
                    }
                    js("window.onG6CloudHistory && window.onG6CloudHistory(" + arr.toString() + ")");
                })
                .addOnFailureListener(e -> js("window.onG6NativeError && window.onG6NativeError(" +
                        JSONObject.quote("Не удалось загрузить историю: " + e.getMessage()) + ")"));
    }

    private class AppBridge {
        @JavascriptInterface
        public void signInGoogle() {
            runOnUiThread(() -> startGoogleSignIn());
        }

        @JavascriptInterface
        public void signOut() {
            auth.signOut();
            credentialManager.clearCredentialStateAsync(
                    new ClearCredentialStateRequest(), new CancellationSignal(),
                    command -> runOnUiThread(command),
                    new CredentialManagerCallback<Void, androidx.credentials.exceptions.ClearCredentialException>() {
                        @Override public void onResult(Void result) { sendAuthState(); }
                        @Override public void onError(@NonNull androidx.credentials.exceptions.ClearCredentialException e) { sendAuthState(); }
                    });
        }

        @JavascriptInterface
        public void saveCloudChats(String json) {
            FirebaseUser user = auth.getCurrentUser();
            if (user == null) return;
            try {
                JSONArray chats = new JSONArray(json);
                for (int i = 0; i < chats.length(); i++) {
                    JSONObject chat = chats.getJSONObject(i);
                    String id = chat.optString("id", "");
                    if (id.isEmpty()) continue;
                    Map<String, Object> data = new HashMap<>();
                    data.put("id", id);
                    data.put("title", chat.optString("title", "Новый чат"));
                    data.put("messages", chat.optJSONArray("messages") == null ? new JSONArray() : chat.optJSONArray("messages").toString());
                    data.put("updatedAt", System.currentTimeMillis());
                    db.collection("users").document(user.getUid()).collection("chats")
                            .document(id).set(data, SetOptions.merge());
                }
            } catch (Exception e) {
                js("window.onG6NativeError && window.onG6NativeError('Не удалось сохранить историю в облако')");
            }
        }

        @JavascriptInterface
        public void loadCloudChats() {
            runOnUiThread(() -> loadCloudChats());
        }
    }
}
