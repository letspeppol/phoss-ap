/*
 * Copyright (C) 2026 Philip Helger (www.helger.com)
 * philip[at]helger[dot]com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.helger.phoss.ap.api.dto;

import java.util.List;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.annotation.style.ReturnsImmutableObject;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * JSON response DTO containing a page of pending pull deliveries and an optional cursor for the
 * next page. Usable both for server-side serialization and client-side deserialization.
 *
 * @since 0.15.0
 */
@Schema (description = "Pending pull deliveries in ascending AP transaction ID order")
public class InboundPullPageResponse
{
  @Schema (description = "Pending deliveries in this page")
  private List <InboundTransactionResponse> items = List.of ();

  @Schema (description = "Exclusive cursor for the next page; null at traversal end. Not a permanent ingestion watermark.")
  private String nextCursor;

  /**
   * Default constructor for JSON deserialization.
   */
  public InboundPullPageResponse ()
  {}

  /**
   * Constructor with all fields.
   *
   * @param aItems
   *        The pending deliveries. May not be <code>null</code>. A copy is stored.
   * @param sNextCursor
   *        The exclusive cursor for the next page, or <code>null</code> at traversal end.
   */
  public InboundPullPageResponse (@NonNull final List <InboundTransactionResponse> aItems,
                                  @Nullable final String sNextCursor)
  {
    items = List.copyOf (aItems);
    nextCursor = sNextCursor;
  }

  /** @return the pending deliveries. Never <code>null</code>. */
  @NonNull
  @ReturnsImmutableObject
  public List <InboundTransactionResponse> getItems ()
  {
    return items;
  }

  /**
   * @param aItems
   *        The pending deliveries to set. May not be <code>null</code>. A copy is stored.
   */
  public void setItems (@NonNull final List <InboundTransactionResponse> aItems)
  {
    items = List.copyOf (aItems);
  }

  /** @return the exclusive cursor for the next page, or <code>null</code> at traversal end. */
  @Nullable
  public String getNextCursor ()
  {
    return nextCursor;
  }

  /**
   * @param sNextCursor
   *        The exclusive cursor to set, or <code>null</code> at traversal end.
   */
  public void setNextCursor (@Nullable final String sNextCursor)
  {
    nextCursor = sNextCursor;
  }
}
