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
package com.helger.phoss.ap.core.forwarding;

import org.jspecify.annotations.NonNull;

import com.helger.base.state.ESuccess;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.phoss.ap.api.mgr.IDocumentForwarder;
import com.helger.phoss.ap.api.model.ForwardingResult;
import com.helger.phoss.ap.api.model.IForwardableDocument;

/**
 * Implementation of {@link IDocumentForwarder} exposing the configuration and delivery-confirmation
 * capabilities of native REST pull delivery. The inbound orchestrator handles queueing and
 * acknowledgement; this adapter does not perform synchronous delivery. Supported only as the
 * primary forwarder.
 *
 * @since 0.15.0
 */
public final class PullDocumentForwarder implements IDocumentForwarder
{
  /** {@inheritDoc} */
  @NonNull
  public String getID ()
  {
    return "pull";
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess initFromConfiguration (@NonNull final IConfigWithFallback aConfig,
                                         @NonNull final String sKeyPrefix)
  {
    return ESuccess.SUCCESS;
  }

  /** {@inheritDoc} */
  @NonNull
  public ForwardingResult forwardDocument (@NonNull final IForwardableDocument aDocument)
  {
    throw new IllegalStateException ("Pull delivery must use the durable inbound handoff, not synchronous forwarding");
  }

  /** {@inheritDoc} */
  public boolean isWithDeliveryConfirmation ()
  {
    // Only explicit C4 acknowledgement completes delivery, not queueing or downloading.
    return true;
  }
}
