Feature: Savings account eligibility
  Banking customers under age 18 cannot open a savings account.

  Background:
    Given the customer applies for a savings account

  @boundary
  Scenario Outline: Minimum customer age
    Given a customer with age <age>
    And a unique customer ID and an Indian customer name
    When the customer applies for a savings account
    Then the application must be <result>

    Examples:
      | age | result   |
      | 17  | REJECTED |
      | 18  | ACCEPTED |
      | 19  | ACCEPTED |
