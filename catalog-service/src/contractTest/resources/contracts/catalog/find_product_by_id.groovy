package contracts.catalog

import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "Should return product details given an existing product ID"
    request {
        method 'GET'
        url '/api/v1/products/f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344'
    }
    response {
        status 200
        headers {
            contentType(applicationJson())
        }
        body([
            success: true,
            code: 200,
            message: "Success",
            data: [
                id: "f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344",
                tenantId: "e27bb998-7c2b-4c71-a7a3-e857f2a35349",
                categoryId: "c0a80123-7c2b-4c71-a7a3-e857f2a35301",
                categoryName: "Trà Sữa",
                productCode: "SP-TRASUATAC",
                productName: "Trà sữa Tắc",
                price: 35000.0,
                unit: "Ly",
                imageUrl: "https://cdn.example.com/images/tra-sua-tac.jpg",
                variants: [
                    [
                        id: "a1b2c3d4-1111-2222-3333-444455556666",
                        sizeCode: "DEFAULT",
                        sizeName: "Tiêu chuẩn",
                        basePrice: 35000.0,
                        sortOrder: 0,
                        isActive: true
                    ]
                ],
                isTopping: false,
                status: "ACTIVE"
            ]
        ])
    }
}
