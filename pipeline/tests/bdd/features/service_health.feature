@live
Feature: Service health endpoints
  Basic liveness checks that the frontend, gateway, and admin-service are
  reachable and self-reporting as healthy.

  Scenario: Frontend answers /healthz
    When I GET "/healthz" on the frontend
    Then the HTTP status is 200

  Scenario: Gateway reports UP
    When I GET "/actuator/health" on the gateway
    Then the HTTP status is 200
    And the response JSON has "status" equal to "UP"

  Scenario: Admin service is reachable
    When I GET "/internal/admin/health" on the admin service
    Then the HTTP status is 200
    And the response JSON has "status" equal to "UP"
