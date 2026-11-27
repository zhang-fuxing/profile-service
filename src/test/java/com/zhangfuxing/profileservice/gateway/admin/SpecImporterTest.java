package com.zhangfuxing.profileservice.gateway.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecImporterTest {

    private final SpecImporter importer = new SpecImporter();

    @Test
    void importsOpenApiOperationWithParamsAndExample() {
        String openapi = """
                {
                  "openapi": "3.0.0",
                  "paths": {
                    "/pets/{id}": {
                      "get": {
                        "operationId": "getPet",
                        "parameters": [
                          {"name": "id", "in": "path", "required": true, "schema": {"type": "string"}},
                          {"name": "verbose", "in": "query", "schema": {"type": "boolean"}}
                        ],
                        "responses": {
                          "200": {
                            "content": {
                              "application/json": {
                                "example": {"id": 1, "name": "Milo"}
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                }
                """;

        SpecImporter.ImportResult result = importer.preview(openapi, "auto", null);

        assertEquals("openapi", result.format());
        assertEquals(1, result.endpointCount());
        assertTrue(result.yaml().contains("id: getpet"));
        assertTrue(result.yaml().contains("path: /pets/{id}"));
        assertTrue(result.yaml().contains("in: PATH"));
        assertTrue(result.yaml().contains("name: Milo"));
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void importsPostmanRequestAndConvertsPathVariable() {
        String postman = """
                {
                  "info": {"name": "demo", "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
                  "item": [
                    {
                      "name": "Get user",
                      "request": {
                        "method": "GET",
                        "url": "{{baseUrl}}/users/:id?verbose=true",
                        "header": [{"key": "X-Tenant", "value": "demo"}]
                      },
                      "response": [
                        {"code": 200, "body": "{\\"ok\\": true, \\"id\\": 7}"}
                      ]
                    }
                  ]
                }
                """;

        SpecImporter.ImportResult result = importer.preview(postman, "auto", null);

        assertEquals("postman", result.format());
        assertEquals(1, result.endpointCount());
        assertTrue(result.yaml().contains("path: /users/{id}"));
        assertTrue(result.yaml().contains("verbose"));
        assertTrue(result.yaml().contains("name: X-Tenant"));
        assertTrue(result.yaml().contains("ok: true"));
    }

    @Test
    void importsHarEntryAndDeduplicatesByMethodAndPath() {
        String har = """
                {
                  "log": {
                    "entries": [
                      {
                        "request": {"method": "GET", "url": "http://localhost:8080/api/items?page=1"},
                        "response": {"status": 200, "content": {"mimeType": "application/json",
                          "text": "{\\"total\\": 2}"}}
                      },
                      {
                        "request": {"method": "GET", "url": "http://localhost:8080/api/items?page=2"},
                        "response": {"status": 200, "content": {"mimeType": "application/json",
                          "text": "{\\"total\\": 2}"}}
                      }
                    ]
                  }
                }
                """;

        SpecImporter.ImportResult result = importer.preview(har, "auto", null);

        assertEquals("har", result.format());
        assertEquals(1, result.endpointCount());
        assertTrue(result.yaml().contains("path: /api/items"));
        assertTrue(result.yaml().contains("name: page"));
        assertTrue(result.yaml().contains("total: 2"));
    }
}
