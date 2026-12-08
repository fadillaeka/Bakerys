package com.example.bakerys

import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest

object SupabaseClient {
    const val SUPABASE_URL = "https://raqjgojlvrimbxfvlejs.supabase.co"
    const val SUPABASE_ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6InJhcWpnb2psdnJpbWJ4ZnZsZWpzIiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTM2MjY4MDYsImV4cCI6MjEwOTIwMjgwNn0.R6e-ilJ74zUgoxvrQO8CZiQ1RAtOcBZ1Lr7jHky2rH4"

    val instance = createSupabaseClient(
        supabaseUrl = SUPABASE_URL,
        supabaseKey = SUPABASE_ANON_KEY
    ) {
        install(Postgrest)
        install(Auth) {
            scheme = "bakerys"
            host = "reset-password"
        }
    }

}
