package contracts.catalog

import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "Should return product details given an existing product ID"
    request {
        method 'GET'
        url '/api/v1/products/1'
    }
    response {
        status 200
        headers {
            contentType(applicationJson())
        }
        body([
            id: 1,
            name: "Special Pho Bo",
            price: 65000.0,
            status: "AVAILABLE",
            description: "Traditional Vietnamese beef noodle soup"
        ])
    }
}
