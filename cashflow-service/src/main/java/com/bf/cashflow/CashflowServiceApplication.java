package com.bf.cashflow;
@org.springframework.boot.autoconfigure.SpringBootApplication
public class CashflowServiceApplication {
    public static void main(String[] args){org.springframework.boot.SpringApplication.run(CashflowServiceApplication.class,args);}

    @org.springframework.context.annotation.Bean
    io.swagger.v3.oas.models.OpenAPI cashflowOpenApi() {
        return new io.swagger.v3.oas.models.OpenAPI()
            .info(new io.swagger.v3.oas.models.info.Info().title("BF Cashflow receipt expenses and Order payments").version("1.1.0"))
            .servers(java.util.List.of(new io.swagger.v3.oas.models.servers.Server().url("/")));
    }
}
