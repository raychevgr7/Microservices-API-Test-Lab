# Microservices-API-Test-Lab

📋 Project Profile: Microservices API Test Lab

This project serves as a modern testing sandbox for microservices architecture, demonstrating the integration and automated testing of the three primary modern communication styles/protocols (REST, gRPC, and GraphQL), backed by a real database running via Docker.

🛠️ Tech Stack

• Language & Framework: Java 17+, Spring Boot
• Communication Protocols:
	• REST (HTTP/1.1 + JSON): For standard client requests and CRUD operations.
	• gRPC (HTTP/2 + Protobuf): For ultra-fast synchronous inter-service communication (backend-to-backend).
	• GraphQL (HTTP + JSON Query): For flexible, tailored frontend queries.
• Database & Containerization: PostgreSQL, managed via Testcontainers and Docker.
• Automated Testing Tools:
	• JUnit 5: Core testing framework.
	• RestAssured: For validating REST and GraphQL API responses (JSONPath).
	• gRPC Stubs (Generated Java Classes): For invoking gRPC methods directly as local functions.

🏛️ Architectural Components (Microservices)

Service	Protocol	Role in the System
Order Service
	REST	Accepts new customer orders and orchestrates the workflow.
Inventory Service
	gRPC	Checks and updates stock levels in real time with maximum performance.
Notification Service
	GraphQL	Provides a flexible history of order notifications and events.


🔄 Example E2E (End-to-End) Test Scenario

1. Trigger: A POST /api/orders request is sent to the Order Service (REST).
2. Persistence: Verified via Testcontainers (PostgreSQL) to ensure the order is accurately saved in the database.
3. Inter-service Communication: The Order Service automatically calls the Inventory Service via gRPC to deduct the product's stock.
4. Validation: A GraphQL query is executed against the Notification Service to confirm that the customer received a notification for the successful order.
