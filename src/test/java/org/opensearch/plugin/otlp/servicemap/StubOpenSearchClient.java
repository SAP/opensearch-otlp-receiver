/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to this file be
 * licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package org.opensearch.plugin.otlp.servicemap;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionType;
import org.opensearch.action.bulk.BulkItemResponse;
import org.opensearch.action.bulk.BulkRequest;
import org.opensearch.action.bulk.BulkResponse;
import org.opensearch.action.fieldcaps.FieldCapabilities;
import org.opensearch.action.fieldcaps.FieldCapabilitiesRequest;
import org.opensearch.action.fieldcaps.FieldCapabilitiesResponse;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.search.ShardSearchFailure;
import org.opensearch.common.document.DocumentField;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.core.common.bytes.BytesArray;
import org.opensearch.search.DocValueFormat;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.search.internal.InternalSearchResponse;
import org.opensearch.transport.client.support.AbstractClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.opensearch.common.xcontent.XContentFactory.jsonBuilder;

/** Minimal OpenSearch client used by service-map unit tests. */
class StubOpenSearchClient extends AbstractClient {

    final List<SearchRequest> searchRequests = new ArrayList<>();
    final List<BulkRequest> bulkRequests = new ArrayList<>();
    final List<FieldCapabilitiesRequest> fieldCapabilitiesRequests = new ArrayList<>();

    private final List<List<Map<String, Object>>> searchResponses;
    private final Set<String> sourceOnlyFields;
    private int searchIndex;

    StubOpenSearchClient(List<List<Map<String, Object>>> searchResponses) {
        this(searchResponses, Set.of());
    }

    StubOpenSearchClient(
            List<List<Map<String, Object>>> searchResponses, Set<String> sourceOnlyFields) {
        super(org.opensearch.common.settings.Settings.EMPTY, null);
        this.searchResponses = searchResponses;
        this.sourceOnlyFields = Set.copyOf(sourceOnlyFields);
    }

    @Override
    @SuppressWarnings("unchecked")
    protected <Request extends ActionRequest, Response extends ActionResponse>
    void doExecute(ActionType<Response> action, Request request, ActionListener<Response> listener) {
        if (request instanceof SearchRequest searchRequest) {
            searchRequests.add(searchRequest);
            List<Map<String, Object>> sources = searchIndex < searchResponses.size()
                ? searchResponses.get(searchIndex++) : Collections.emptyList();
            try {
                listener.onResponse((Response) buildSearchResponse(sources));
            } catch (IOException e) {
                listener.onFailure(e);
            }
        } else if (request instanceof FieldCapabilitiesRequest fieldCapabilitiesRequest) {
            fieldCapabilitiesRequests.add(fieldCapabilitiesRequest);
            Map<String, Map<String, FieldCapabilities>> fields = new HashMap<>();
            for (String field : fieldCapabilitiesRequest.fields()) {
                boolean sourceOnly = sourceOnlyFields.contains(field);
                fields.put(field, Map.of(
                    sourceOnly ? "text" : "keyword",
                    new FieldCapabilities(
                        field, sourceOnly ? "text" : "keyword", true, !sourceOnly,
                        null, null, null, Map.of())));
            }
            listener.onResponse((Response) new FieldCapabilitiesResponse(
                new String[]{"otel-v1-apm-span-test"}, fields));
        } else if (request instanceof BulkRequest bulkRequest) {
            bulkRequests.add(bulkRequest);
            listener.onResponse((Response) new BulkResponse(new BulkItemResponse[0], 0));
        } else {
            listener.onFailure(new UnsupportedOperationException(
                "Unexpected: " + request.getClass()));
        }
    }

    @Override
    public void close() {}

    private static SearchResponse buildSearchResponse(
            List<Map<String, Object>> sources) throws IOException {
        SearchHit[] hits = new SearchHit[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            var builder = jsonBuilder();
            builder.map(sources.get(i));
            SearchHit hit = new SearchHit(i, "id" + i, null, null);
            hit.sourceRef(new BytesArray(builder.toString()));
            for (String field : List.of(
                    "traceId", "spanId", "parentSpanId", "serviceName",
                    "kind", "name", "endTime", "indexedAt")) {
                Object value = sources.get(i).get(field);
                if (value != null) {
                    hit.setDocumentField(field, new DocumentField(field, List.of(value)));
                }
            }
            addAttributeDocumentFields(hit, "attributes.", sources.get(i).get("attributes"));
            Object resource = sources.get(i).get("resource");
            if (resource instanceof Map<?, ?> resourceMap) {
                addAttributeDocumentFields(
                    hit, "resource.attributes.", resourceMap.get("attributes"));
            }
            hit.sortValues(new Object[]{"id" + i}, new DocValueFormat[]{DocValueFormat.RAW});
            hits[i] = hit;
        }
        SearchHits searchHits = new SearchHits(hits, null, 1.0f);
        InternalSearchResponse internal = new InternalSearchResponse(
            searchHits, null, null, null, false, false, 1);
        return new SearchResponse(internal, null, 1, 1, 0, 0,
            ShardSearchFailure.EMPTY_ARRAY, SearchResponse.Clusters.EMPTY);
    }

    private static void addAttributeDocumentFields(
            SearchHit hit, String prefix, Object attributes) {
        if (!(attributes instanceof Map<?, ?> attributeMap)) {
            return;
        }
        attributeMap.forEach((key, value) -> {
            if (key instanceof String stringKey
                    && (value instanceof String || value instanceof Number || value instanceof Boolean)) {
                hit.setDocumentField(prefix + stringKey,
                    new DocumentField(prefix + stringKey, List.of(value)));
            }
        });
    }
}
