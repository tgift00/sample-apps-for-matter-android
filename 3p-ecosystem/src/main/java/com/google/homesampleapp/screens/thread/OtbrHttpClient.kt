/*
 * Copyright 2024 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.homesampleapp.screens.thread

import com.google.android.gms.threadnetwork.ThreadNetworkCredentials
import com.google.common.io.BaseEncoding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * OtbrHttp object has some useful methods, enums and properties for getting/setting information to
 * OpenThread Border Routers using the HTTP REST API:
 * https://github.com/openthread/ot-br-posix/blob/main/src/rest/openapi.yaml
 */
object OtbrHttpClient {
  enum class Verbs {
    GET,
    POST,
    PUT,
    DELETE
  }

  /** what is generally an OK response */
  val okResponses =
      setOf(
          HttpURLConnection.HTTP_OK,
          HttpURLConnection.HTTP_CREATED,
          HttpURLConnection.HTTP_ACCEPTED,
          HttpURLConnection.HTTP_NOT_AUTHORITATIVE,
          HttpURLConnection.HTTP_NO_CONTENT,
          HttpURLConnection.HTTP_RESET,
          HttpURLConnection.HTTP_PARTIAL)

  /**
   * Creates credentials in the format used by the OTBR HTTP server. See its documentation in
   * https://github.com/openthread/ot-br-posix/blob/main/src/rest/openapi.yaml#L215
   */
  fun createJsonCredentialsObject(newCredentials: ThreadNetworkCredentials): JSONObject {
    // Current ot-br-posix REST API uses case-sensitive camelCase keys (see src/rest/names.hpp).
    // Older OTBR builds used PascalCase ("ActiveDataset", "PendingTimestamp", "Delay"), which
    // newer builds silently ignore, resulting in "400 Bad Request" (no delay timer).
    val jsonTimestamp = JSONObject()
    jsonTimestamp.put("seconds", System.currentTimeMillis() / 1000)
    jsonTimestamp.put("ticks", 0)
    jsonTimestamp.put("authoritative", false)

    val jsonQuery = JSONObject()
    jsonQuery.put(
        "activeDataset", BaseEncoding.base16().encode(newCredentials.activeOperationalDataset))
    jsonQuery.put("pendingTimestamp", jsonTimestamp)
    // delay of committing the pending set into active set: 10000ms
    jsonQuery.put("delay", 10000)

    Timber.d(jsonQuery.toString())

    return jsonQuery
  }

  /**
   * Suspend function that generically creates an HTTP request and gives back its response. This was
   * created mostly for interacting with the OTBR HTTP, but it is generic enough for general use.
   *
   * When using a GET for a credential, you may either use [acceptMimeType] == "text/plain", which
   * will return the credentials in hex/base16 TLV format, or [acceptMimeType] ==
   * "application/json", which will return the credentials in JSON format. See the OpenThread HTTP
   * Rest API for more information (link above)
   */
  suspend fun createJsonHttpRequest(
      url: URL,
      verb: Verbs,
      postPayload: String = "",
      contentTypeMimeType: String = "application/json",
      acceptMimeType: String = "application/json",
  ): Pair<HttpURLConnection, String> {

    // Use IO Dispatcher so it doesn't block the UI thread
    return withContext(Dispatchers.IO) {
      // typecasting the connection exposes additional methods and properties
      val urlConnection = url.openConnection() as HttpURLConnection
      var content = ""

      urlConnection.connectTimeout = 3000 /* ms */
      // Without a read timeout, a border router that never answers leaves the UI spinning forever.
      urlConnection.readTimeout = 10000 /* ms */
      urlConnection.setRequestProperty("Accept", acceptMimeType)
      urlConnection.setRequestProperty("User-Agent", "Mozilla/5.0")

      urlConnection.requestMethod =
          when (verb) {
            Verbs.GET -> "GET"
            Verbs.POST -> "POST"
            Verbs.DELETE -> "DELETE"
            Verbs.PUT -> "PUT"
          }

      when (verb) {
        Verbs.POST,
        Verbs.PUT -> {
          urlConnection.doOutput = true
          urlConnection.setRequestProperty("Content-Type", contentTypeMimeType)
          val payloadBytes = postPayload.toByteArray(StandardCharsets.UTF_8)
          urlConnection.setFixedLengthStreamingMode(payloadBytes.size)
          urlConnection.outputStream.use { outputStream ->
            outputStream.write(payloadBytes)
            outputStream.flush()
          }
          // Read the response here (bounded by readTimeout) so callers get the code and body.
          val response = urlConnection.responseCode
          val stream =
              if (response >= 400) urlConnection.errorStream else urlConnection.inputStream
          content = stream?.use { String(it.readBytes(), StandardCharsets.UTF_8) } ?: ""
          Timber.d("$verb response: $response [$content]")
        }
        Verbs.GET,
        Verbs.DELETE -> {
          urlConnection.inputStream.use {
            content = String(it.readBytes(), StandardCharsets.UTF_8)
            val response = urlConnection.responseCode
            Timber.d("$verb response: $response")
          }
        }
        else -> {
          Timber.e("HTTP verb not supported")
        }
      }

      Pair(urlConnection, content)
    }
  }
}
