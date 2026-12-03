/*
 * Copyright 2021 Green Mushroom
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package me.gm.cleaner.plugin.data.github

import android.content.Context
import me.gm.cleaner.plugin.ktx.hasWifiTransport
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.scalars.ScalarsConverterFactory
import retrofit2.http.GET
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

interface ReadmeService {
    @get:GET("README.md")
    val en: Call<String>

    @get:GET("README_zh-CN.md")
    val zh: Call<String>

    companion object {
        const val BASE_URL =
            "https://raw.githubusercontent.com/Mzdyl/Media-Provider-Manager/Re/"

        fun create(context: Context): ReadmeService {
            val appContext = context.applicationContext
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val cacheControl = if (appContext.hasWifiTransport) {
                        CacheControl.Builder()
                            .maxAge(7, TimeUnit.DAYS)
                            .build()
                    } else {
                        CacheControl.Builder()
                            .maxStale(28, TimeUnit.DAYS)
                            .build()
                    }
                    val request = chain.request().newBuilder()
                        .cacheControl(cacheControl)
                        .build()
                    try {
                        chain.proceed(request)
                    } catch (e: IOException) {
                        val fallbackRequest = chain.request().newBuilder()
                            .cacheControl(CacheControl.FORCE_CACHE)
                            .build()
                        val fallbackResponse = chain.proceed(fallbackRequest)
                        if (fallbackResponse.code() == 504) {
                            fallbackResponse.close()
                            throw e
                        }
                        fallbackResponse
                    }
                }
                .cache(Cache(File(appContext.cacheDir, "okhttp"), 1024L * 1024L))
                .build()

            return Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(client)
                .addConverterFactory(ScalarsConverterFactory.create())
                .build()
                .create(ReadmeService::class.java)
        }
    }
}
