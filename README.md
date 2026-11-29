# MuseBuzz Android App

Native Android music streaming client built with **Jetpack Compose**, **Media3 (ExoPlayer)**, **Room**, and **Supabase**.

---

## Features

* **Authentication:** Native Google Sign-In via Android Credential Manager (`androidx.credentials`) backed by Supabase Auth.
* **Music Playback:** Background audio playback and media notifications powered by Jetpack Media3 (`MediaSessionService` + `ExoPlayer`).
* **Offline Mode & Sync:** Local Room database caching, WorkManager + foreground download service (`MusicDownloadService`) for offline tracks, and outbox sync for likes, playlists, and saved library items.
* **Hybrid & Semantic Search:** Multi-token keyword/fuzzy search + ICU cross-script transliteration + 768-dimensional vector vibe matching via a Supabase Edge Function (`embed-query`) and `pgvector` (`match_songs`).

---

## Tech Stack

* **UI:** Kotlin, Jetpack Compose, Material 3, Navigation Compose, Coil
* **Backend:** Supabase (`Postgrest`, `Storage`, `Auth`, `Edge Functions`)
* **Playback:** AndroidX Media3 (`exoplayer`, `session`, `ui`)
* **Local Persistence & Sync:** Room (`2.8.5` with KSP), WorkManager, Ktor Client
* **SDK Targets:** `minSdk = 26`, `targetSdk = 37`, `compileSdk = 37`, Java `11`

---

## Project Setup (For Cloning & Building)

### 1. Create `.env` from `.env.example`
Copy `.env.example` to `.env` in the project root and fill in your values:

```env
SUPABASE_URL="https://your-project-id.supabase.co"
SUPABASE_ANON_KEY="your-supabase-anon-key"
GOOGLE_WEB_CLIENT_ID="your-google-oauth-web-client-id.apps.googleusercontent.com"
```

* Gradle reads **only** these 3 keys from `.env` at compile time and injects them into `BuildConfig`.
* `.env` is ignored by `.gitignore` and is never packaged into the APK.

### 2. Configure Google Sign-In
1. In **Google Cloud Console**, create:
   * A **Web OAuth 2.0 Client ID** → put this in `.env` as `GOOGLE_WEB_CLIENT_ID` and in **Supabase Dashboard → Authentication → Providers → Google**.
   * An **Android OAuth 2.0 Client ID** with package name `com.musebuzz.app` and your machine's debug (or release) keystore **SHA-1** fingerprint.
2. Make sure **Supabase Row Level Security (RLS)** is enabled on all tables and storage buckets.

### 3. Enable Semantic Search (`embed-query` Edge Function)
`GEMINI_API_KEY` is **never** stored in `.env` or inside the Android APK. Semantic search calls a Supabase Edge Function instead:

1. In **Supabase Dashboard → Edge Functions → Secrets**, add:
   * **Name:** `GEMINI_API_KEY`
   * **Value:** Your Google Gemini API key
2. Create and deploy an Edge Function named **`embed-query`** with **Verify JWT with legacy secret** turned **OFF** (the function validates the user's JWT directly in code):

```ts
import { createClient } from "npm:@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "Method not allowed" }), {
      status: 405,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  try {
    const authHeader = req.headers.get("Authorization");
    if (!authHeader) {
      return new Response(JSON.stringify({ error: "Missing Authorization header" }), {
        status: 401,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const supabase = createClient(
      Deno.env.get("SUPABASE_URL") ?? "",
      Deno.env.get("SUPABASE_ANON_KEY") ?? "",
      { global: { headers: { Authorization: authHeader } } }
    );

    const { data: { user }, error: authError } = await supabase.auth.getUser();
    if (authError || !user) {
      return new Response(JSON.stringify({ error: "Unauthorized" }), {
        status: 401,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const body = await req.json().catch(() => ({}));
    const text = typeof body?.text === "string" ? body.text.trim() : "";
    if (!text) {
      return new Response(JSON.stringify({ error: "Query text is required" }), {
        status: 400,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }
    if (text.length > 300) {
      return new Response(JSON.stringify({ error: "Query text too long" }), {
        status: 400,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const geminiApiKey = Deno.env.get("GEMINI_API_KEY")?.trim();
    if (!geminiApiKey) {
      return new Response(JSON.stringify({ error: "Server missing GEMINI_API_KEY" }), {
        status: 500,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    const geminiRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:embedContent?key=${geminiApiKey}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          content: { parts: [{ text }] },
          outputDimensionality: 768,
        }),
      }
    );

    if (!geminiRes.ok) {
      const errText = await geminiRes.text();
      return new Response(
        JSON.stringify({ error: "Gemini API error", details: errText }),
        { status: 502, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const geminiJson = await geminiRes.json();
    const values = geminiJson?.embedding?.values;
    if (!Array.isArray(values) || values.length === 0) {
      return new Response(JSON.stringify({ error: "Empty embedding returned" }), {
        status: 502,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    }

    return new Response(JSON.stringify({ values }), {
      status: 200,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  } catch (err) {
    return new Response(
      JSON.stringify({ error: err instanceof Error ? err.message : "Internal error" }),
      { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  }
});
```

### 4. Build & Run
Open the project in **Android Studio**, sync Gradle, and run the `app` configuration—or build from the command line:

```bash
./gradlew :app:assembleDebug
```
