# holds-and-refunds

## sweeper
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: timed-out,held,sweeper
English question: Why can an expired seat still show held?
English answer: The seat remains held until the expiry job finishes releasing it.
Arabic question: لماذا يظل المقعد محجوزًا بعد انتهاء المهلة؟
Arabic answer: يظل المقعد محجوزًا حتى تكتمل عملية تحريره بعد انتهاء المهلة.

## race
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: someone,pick,seat
English question: What if someone picks my seat first?
English answer: That pick fails. Your previously held places remain held for the rest of their original time.
Arabic question: ماذا لو اختار شخص آخر مقعدي قبلي؟
Arabic answer: يفشل اختيار هذا المقعد، وتظل أماكنك السابقة محجوزة حتى نهاية مهلتها الأصلية.

## hold-start
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: hold,seconds,start
English question: When does the hold start?
English answer: The first seat or standing pick starts a 300-second hold. It is never extended.
Arabic question: متى يبدأ الحجز المؤقت؟
Arabic answer: يبدأ الحجز المؤقت لمدة 300 ثانية عند اختيار أول مقعد أو مكان وقوف. لا تُمدد المهلة.

## hold-add
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: extend,add,hold
English question: Does adding a seat extend the hold?
English answer: New picks join the existing hold. Its original 300-second deadline never changes.
Arabic question: هل تمدد إضافة مقعد مهلة الحجز؟
Arabic answer: تنضم الاختيارات الجديدة إلى الحجز الحالي. لا تتغير مهلة الحجز الأصلية البالغة 300 ثانية.

## standing-pick
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: add,standing
English question: Can I add standing places?
English answer: You can select available standing places on the seat map for the coach and journey.
Arabic question: هل يمكنني إضافة أماكن وقوف؟
Arabic answer: يمكنك اختيار أماكن الوقوف المتاحة في العربة والمسار من خريطة المقاعد.

## deselect
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: deselect,release,seat
English question: What happens when I deselect a seat?
English answer: Deselecting releases that seat. Other picks retain the original 300-second hold deadline.
Arabic question: ماذا يحدث عندما ألغي اختيار مقعد؟
Arabic answer: يُحرر ذلك المقعد، وتظل المهلة الأصلية البالغة 300 ثانية للاختيارات الأخرى.

## release-last
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: last,deselect,release
English question: What if I release the last place?
English answer: Releasing the last selection ends the hold.
Arabic question: ماذا يحدث إذا حررت آخر مكان؟
Arabic answer: ينتهي الحجز المؤقت عند تحرير آخر مكان مختار.

## checkout
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: pay,checkout,payment
English question: Where do I pay?
English answer: After choosing seats, use Continue to payment. Enter card details only in the secure checkout form.
Arabic question: أين أدفع؟
Arabic answer: بعد اختيار المقاعد، اضغط على متابعة الدفع وأدخل بيانات البطاقة في نموذج الدفع الآمن فقط.

## checkout-clock
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: checkout,extend,restart
English question: Does checkout restart the timer?
English answer: Checkout continues the original 300-second hold from the first pick. It cannot extend it.
Arabic question: هل تعيد صفحة الدفع تشغيل المؤقت؟
Arabic answer: تستمر مهلة الحجز الأصلية البالغة 300 ثانية من الاختيار الأول. لا يمكن تمديدها.

## decline
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: decline,card,retry
English question: What if my card is declined?
English answer: You can try again if there is time left on the original 300-second hold.
Arabic question: ماذا أفعل إذا رُفضت بطاقتي؟
Arabic answer: يمكنك المحاولة مرة أخرى إذا تبقى وقت من مهلة الحجز الأصلية البالغة 300 ثانية.

## payment-wins
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: expiry,succeeds,payment
English question: What if payment succeeds at expiry?
English answer: If payment has already succeeded, it wins over expiry and the booking is confirmed.
Arabic question: ماذا لو نجح الدفع عند انتهاء المهلة؟
Arabic answer: إذا نجح الدفع بالفعل، يُؤكد الحجز حتى عند انتهاء المهلة.

## processing
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: processing,payment
English question: What if payment is still processing?
English answer: The system keeps the seats held while it waits for payment to settle.
Arabic question: ماذا لو كان الدفع لا يزال قيد المعالجة؟
Arabic answer: تظل المقاعد محجوزة إلى أن تتضح نتيجة الدفع.

## own-cancel
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: cancel,own,another
English question: Can I cancel someone else's booking?
English answer: Passenger cancellation is available only for your own eligible bookings.
Arabic question: هل يمكنني إلغاء حجز شخص آخر؟
Arabic answer: يمكن للمسافر إلغاء حجوزاته المؤهلة فقط.

## cutoff
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: cancel,cutoff,departure
English question: What is the cancellation cutoff?
English answer: Cancel your eligible confirmed booking before the train leaves your boarding stop.
Arabic question: ما آخر موعد للإلغاء؟
Arabic answer: ألغِ حجزك المؤكد والمؤهل قبل مغادرة القطار محطة ركوبك.

## full-refund
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: full,refund,cancel
English question: Is the card refund full?
English answer: A cancelled card booking is refunded in full to the card used to pay.
Arabic question: هل يُسترد كامل المبلغ إلى البطاقة؟
Arabic answer: يُرد كامل مبلغ الحجز الملغى إلى البطاقة التي استُخدمت في الدفع.

## refund-status
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: refund,pending,failed
English question: Where do I see a pending or failed refund?
English answer: My bookings shows refund status separately from booking status. Contact support if a refund fails.
Arabic question: أين أرى حالة رد المبلغ؟
Arabic answer: تعرض صفحة حجوزاتي حالة رد المبلغ منفصلة عن حالة الحجز. تواصل مع الدعم إذا تعذر رد المبلغ.

## unpaid-expiry
Source: docs/ARCHITECTURE.md, flows 3–6
Keywords: unpaid,timeout,refund
English question: Is an unpaid timeout refunded?
English answer: When an unpaid hold expires, there is no charge to refund.
Arabic question: هل أسترد مبلغًا عند انتهاء مهلة حجز غير مدفوع؟
Arabic answer: عند انتهاء مهلة الحجز غير المدفوع لا يوجد مبلغ خُصم لرده.
