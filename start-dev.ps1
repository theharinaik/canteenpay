$env:SPRING_PROFILES_ACTIVE = "dev"
$env:POSTGRES_DB = "canteenpay"
$env:POSTGRES_USER = "canteenpay_user"
$env:DB_URL = "jdbc:postgresql://localhost:5432/canteenpay"
$env:DB_USERNAME = $env:POSTGRES_USER

function Read-Secret($label) {
  $s = Read-Host $label -AsSecureString
  $v = [System.Net.NetworkCredential]::new("", $s).Password.Trim()
  if ([string]::IsNullOrEmpty($v)) { throw "$label was empty. Run the script again." }
  return $v
}

$env:POSTGRES_PASSWORD = Read-Secret "Database password"
$env:DB_PASSWORD = $env:POSTGRES_PASSWORD
$env:RAZORPAY_KEY_ID = (Read-Host "Razorpay Key ID").Trim()
if (-not $env:RAZORPAY_KEY_ID.StartsWith("rzp_test_")) { throw "Key ID must start with rzp_test_" }
$env:RAZORPAY_KEY_SECRET = Read-Secret "Razorpay Key Secret"
$env:RAZORPAY_WEBHOOK_SECRET = Read-Secret "Webhook secret"

"Key ID length: $($env:RAZORPAY_KEY_ID.Length)  Secret length: $($env:RAZORPAY_KEY_SECRET.Length)  Webhook secret length: $($env:RAZORPAY_WEBHOOK_SECRET.Length)"
